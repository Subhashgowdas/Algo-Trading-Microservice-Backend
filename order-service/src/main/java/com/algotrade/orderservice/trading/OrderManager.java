package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.BrokerOrderReport;
import com.algotrade.orderservice.broker.Brokers;
import com.algotrade.orderservice.broker.ErrorCategory;
import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.broker.OrderUpdateListener;
import com.algotrade.orderservice.broker.SendResult;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.paper.PaperAccount;
import com.algotrade.orderservice.paper.PaperAccounts;
import com.algotrade.orderservice.paper.PaperExchange;

/**
 * Owns every plan's orders from creation to final state, for any broker behind a
 * {@link BrokerAdapter}. The rules that keep money safe:
 * <ul>
 *   <li><b>Stored before sent.</b> An order is saved as PENDING_SEND and committed before the
 *       broker is called, so a crash mid-send leaves a row the reconciler finds by tag.</li>
 *   <li><b>Never re-sent blindly.</b> A send with no trustworthy answer is UNKNOWN and looked up by
 *       tag at 2, 5, 15 and 30 seconds; only an order the broker confirms it does not have is
 *       replaced.</li>
 *   <li><b>Legal moves only.</b> Every answer and update passes {@link OrderStatus#canMoveTo};
 *       a refused one is journalled as an alert, never applied. Repeats are ignored.</li>
 *   <li><b>Never unprotected.</b> A refused or broker-cancelled stop closes the position at
 *       market.</li>
 *   <li><b>One at a time per user.</b> Every change locks the user's account row first.</li>
 * </ul>
 * Broker calls happen outside database transactions. Work that follows a change (sending the
 * stop and target after an entry fill, cancelling the other leg after an exit) is queued and run
 * on the same thread after the change commits, so a paper fill that triggers more fills is
 * processed in order without deep recursion.
 */
@Component
public class OrderManager implements OrderUpdateListener {

	private static final Logger log = LoggerFactory.getLogger(OrderManager.class);

	/** When an UNKNOWN order is looked up, after it was sent; not found after the last: it never arrived. */
	static final List<Duration> LOOKUPS = List.of(Duration.ofSeconds(2), Duration.ofSeconds(5),
			Duration.ofSeconds(15), Duration.ofSeconds(30));
	/** A lookup that failed (broker unreachable) is tried again after this. */
	static final Duration LOOKUP_RETRY = Duration.ofSeconds(60);

	private static final Set<OrderStatus> LIVE = EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.OPEN,
			OrderStatus.UNKNOWN);
	private static final Set<OrderRole> PROTECTIVE = EnumSet.of(OrderRole.STOP, OrderRole.TARGET);

	private final Brokers brokers;
	private final TradePlanRepository plans;
	private final BrokerOrderRepository orders;
	private final PaperAccounts accounts;
	private final Journal journal;
	private final Clock clock;
	private final TransactionTemplate transactions;

	private final ThreadLocal<Deque<Runnable>> queue = new ThreadLocal<>();
	private final ThreadLocal<List<Runnable>> staged = new ThreadLocal<>();
	private volatile boolean ready;

	public OrderManager(Brokers brokers, TradePlanRepository plans, BrokerOrderRepository orders,
			PaperAccounts accounts, Journal journal, Clock clock, TransactionTemplate transactions) {
		this.brokers = brokers;
		this.plans = plans;
		this.orders = orders;
		this.accounts = accounts;
		this.journal = journal;
		this.clock = clock;
		this.transactions = transactions;
	}

	// ================================================================ requests from traders

	/**
	 * Decides and stores a plan; an approved plan sets its money aside and sends its entry.
	 *
	 * @param clientKey the client's idempotency key: a plan already made with it is returned instead
	 * @param decider   the discipline engine's decision, made with the user's account locked
	 * @return the plan's id
	 */
	public long submit(long userId, PlanRequest request, String clientKey, Function<PaperAccount, Decision> decider) {
		return drive(() -> {
			PaperAccount account = accounts.locked(userId);
			if (clientKey != null) {
				Optional<TradePlan> seen = plans.findByUserIdAndClientKey(userId, clientKey);
				if (seen.isPresent()) {
					return seen.get().getId();
				}
			}
			requireReady();
			Decision decision = decider.apply(account);
			Instant now = clock.instant();
			TradePlan plan = plans.save(TradePlan.decided(userId, request, decision, clientKey, now));
			if (!decision.approved()) {
				journal.plan(plan, "PLAN_REJECTED",
						decision.failures().stream().map(Check::code).collect(Collectors.joining(", ")));
				return plan.getId();
			}
			journal.plan(plan, "PLAN_ACCEPTED", plan.getSide() + " " + plan.getQuantity() + " " + plan.getInstrument()
					+ ", risk " + plan.getRiskAmount() + ".");
			if (isPaper(plan)) {
				account.block(plan.getBlockedAmount(), now);
			}
			OrderType type = plan.getEntryType() == EntryType.MARKET ? OrderType.MARKET : OrderType.LIMIT;
			newOrder(plan, OrderRole.ENTRY, plan.entrySide(), type, plan.getEntryPrice(), null);
			return plan.getId();
		});
	}

	/** Closes an open position: its stop and target are cancelled first, then the exit goes at market. */
	public void exit(long userId, long planId) {
		drive(() -> {
			accounts.locked(userId);
			requireReady();
			startExit(find(userId, planId), ExitReason.MANUAL);
			return null;
		});
	}

	/** Cancels a plan still waiting for its entry; it becomes CANCELLED when the broker confirms. */
	public void cancel(long userId, long planId) {
		drive(() -> {
			accounts.locked(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				throw TradingException.conflict("NOT_PENDING",
						"Only a plan waiting for its entry can be cancelled; this one is " + plan.getStatus() + ".");
			}
			journal.plan(plan, "CANCEL_REQUESTED", "Cancel asked for.");
			live(plan, EnumSet.of(OrderRole.ENTRY)).forEach(this::requestCancel);
			return null;
		});
	}

	/** The kill switch: cancels every entry still waiting, for one user. Positions keep their stops. */
	public int cancelWaitingEntries(long userId, String why) {
		return drive(() -> {
			accounts.locked(userId);
			List<TradePlan> waiting = plans.findByUserIdAndStatus(userId, PlanStatus.PENDING_ENTRY);
			for (TradePlan plan : waiting) {
				journal.plan(plan, "KILL_SWITCH", "Waiting entry cancelled: " + why);
				live(plan, EnumSet.of(OrderRole.ENTRY)).forEach(this::requestCancel);
			}
			return waiting.size();
		});
	}

	/** Users with entries still waiting (for the platform kill switch). */
	public List<Long> usersWithWaitingEntries() {
		return plans.findByStatus(PlanStatus.PENDING_ENTRY).stream().map(TradePlan::getUserId).distinct().toList();
	}

	// ================================================================ from brokers

	/** A broker's update (fill, cancel, reject), in any order and possibly repeated. */
	@Override
	public void onUpdate(String brokerCode, long userId, BrokerOrderReport report) {
		Runnable task = () -> inTransaction(() -> {
			applyUpdate(brokerCode, userId, report);
			return null;
		});
		Deque<Runnable> running = queue.get();
		if (running != null) {
			running.add(task); // reported during a call we made: handled after it, in order
			return;
		}
		runQueued(task);
	}

	/**
	 * Settles an order whose outcome is not known (or whose cancel is not confirmed) by asking the
	 * broker for it by tag. Called by the {@link Reconciler}.
	 *
	 * @param startup true while recovering after a restart: an order the broker does not have was
	 *                certainly never sent, so it is concluded at once
	 */
	public void lookup(long orderId, boolean startup) {
		if (queue.get() != null) {
			queue.get().add(() -> lookupNow(orderId, startup));
			return;
		}
		runQueued(() -> lookupNow(orderId, startup));
	}

	public boolean isReady() {
		return ready;
	}

	/** Recovery after start-up is done: new orders may be placed. */
	public void markReady() {
		ready = true;
	}

	// ================================================================ running work

	/** Runs {@code body} in a transaction, then the work it queued, on this thread. */
	private <T> T drive(Supplier<T> body) {
		if (queue.get() != null) {
			throw new IllegalStateException("Order work started inside order work");
		}
		requireNoTransaction();
		Deque<Runnable> work = new ArrayDeque<>();
		queue.set(work);
		try {
			T result = inTransaction(body);
			drain(work);
			return result;
		} finally {
			queue.remove();
		}
	}

	private void runQueued(Runnable first) {
		requireNoTransaction();
		Deque<Runnable> work = new ArrayDeque<>();
		queue.set(work);
		try {
			work.add(first);
			drain(work);
		} finally {
			queue.remove();
		}
	}

	private void drain(Deque<Runnable> work) {
		Runnable task;
		while ((task = work.poll()) != null) {
			try {
				task.run();
			} catch (RuntimeException e) {
				// The order rows say where things stand; the reconciler settles what is left open.
				log.error("Order task failed; the reconciler will settle what it left", e);
			}
		}
	}

	/** A transaction whose queued follow-up work runs only if it commits. */
	private <T> T inTransaction(Supplier<T> body) {
		List<Runnable> mine = new ArrayList<>();
		staged.set(mine);
		try {
			T result = transactions.execute(status -> body.get());
			queue.get().addAll(mine);
			return result;
		} finally {
			staged.remove();
		}
	}

	private void later(Runnable task) {
		List<Runnable> into = staged.get();
		if (into == null) {
			throw new IllegalStateException("Follow-up work must be queued inside a transaction");
		}
		into.add(task);
	}

	// ================================================================ sending

	private BrokerOrder newOrder(TradePlan plan, OrderRole role, OrderSide side, OrderType type, BigDecimal limit,
			BigDecimal trigger) {
		BrokerOrder order = orders.save(BrokerOrder.pending(plan, role, side, type, limit, trigger, clock.instant()));
		journal.order(order, "ORDER_CREATED", role + " " + side + " " + order.getQuantity() + " " + type
				+ (limit != null ? " limit " + limit : "") + (trigger != null ? " trigger " + trigger : "")
				+ ", tag " + order.getTag() + ".");
		long id = order.getId();
		later(() -> send(id));
		return order;
	}

	private void send(long orderId) {
		BrokerOrder order = inTransaction(() -> {
			BrokerOrder found = lockedOrder(orderId);
			if (found == null || found.getStatus() != OrderStatus.PENDING_SEND) {
				return null;
			}
			if (found.getCancelRequestedAt() != null) {
				// Cancelled before it went out (e.g. the target, when the stop was refused): never send it.
				apply(found, OrderStatus.CANCELLED, null, null, "Cancelled before it was sent.");
				return null;
			}
			found.sending(clock.instant());
			return found;
		});
		if (order == null) {
			return;
		}
		OrderRequest request = new OrderRequest(order.getUserId(), order.getTag(), order.getInstrument(),
				order.getSide(), order.getType(), order.getQuantity(), order.getLimitPrice(), order.getTriggerPrice());
		SendResult result = call(order.getBrokerCode(), adapter -> adapter.place(request));
		inTransaction(() -> {
			applySend(orderId, result);
			return null;
		});
	}

	private void sendCancel(long orderId) {
		BrokerOrder order = inTransaction(() -> {
			BrokerOrder found = lockedOrder(orderId);
			return found != null && found.getStatus() == OrderStatus.OPEN && found.getBrokerOrderId() != null ? found
					: null;
		});
		if (order == null) {
			return;
		}
		SendResult result = call(order.getBrokerCode(), adapter -> adapter.cancel(order.getUserId(),
				order.getBrokerOrderId()));
		if (result instanceof SendResult.Rejected) {
			// Usually: it filled or was cancelled a moment ago. The broker's book says which.
			lookupNow(orderId, false);
		}
		// Accepted: the CANCELLED update follows. Unknown: the reconciler asks again after a while.
	}

	/** Calls the adapter; a missing adapter refuses, an adapter that throws is UNKNOWN (never retried). */
	private SendResult call(String brokerCode, Function<BrokerAdapter, SendResult> send) {
		Optional<BrokerAdapter> adapter = brokers.find(brokerCode);
		if (adapter.isEmpty()) {
			return new SendResult.Rejected(ErrorCategory.BROKER_DOWN, "No connection to " + brokerCode + ".");
		}
		try {
			return send.apply(adapter.get());
		} catch (RuntimeException e) {
			log.error("{} adapter failed during a send; treating the outcome as unknown", brokerCode, e);
			return new SendResult.Unknown(e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	private void applySend(long orderId, SendResult result) {
		BrokerOrder order = lockedOrder(orderId);
		Instant now = clock.instant();
		switch (result) {
			case SendResult.Accepted accepted -> {
				order.knownAs(accepted.brokerOrderId(), now);
				if (order.getStatus() == OrderStatus.PENDING_SEND || order.getStatus() == OrderStatus.UNKNOWN) {
					order.moveTo(OrderStatus.OPEN, null, null, null, now);
					journal.order(order, "ORDER_ACCEPTED", "Accepted by the broker as " + accepted.brokerOrderId() + ".");
					afterOpen(order);
				}
				// Already further on: the broker's update arrived before its answer.
			}
			case SendResult.Rejected rejected -> apply(order, OrderStatus.REJECTED, null, rejected.category().name(),
					rejected.message());
			case SendResult.Unknown unknown -> {
				if (order.moveTo(OrderStatus.UNKNOWN, null, null, unknown.detail(), now)) {
					order.lookupAt(base(order).plus(LOOKUPS.getFirst()), now);
					journal.order(order, "ORDER_UNKNOWN", "No answer from the broker (" + unknown.detail()
							+ "); checking by tag " + order.getTag() + ", never re-sending.");
				}
			}
		}
	}

	// ================================================================ updates

	private void applyUpdate(String brokerCode, long userId, BrokerOrderReport report) {
		accounts.locked(userId);
		BrokerOrder order = orders.findByTag(report.tag()).orElse(null);
		if (order == null || order.getUserId() != userId || !order.getBrokerCode().equals(brokerCode)) {
			log.warn("{} update for tag {} that is not ours; ignored", brokerCode, report.tag());
			return;
		}
		order.knownAs(report.brokerOrderId(), clock.instant());
		alertPartialFill(order, report);
		apply(order, report.status(), report.fillPrice(), report.brokerStatus(), report.message());
	}

	/**
	 * Part of the order filled before the broker cancelled or rejected the rest. Not settled
	 * automatically yet: the units filled are a position at the broker, so a person must look.
	 */
	private void alertPartialFill(BrokerOrder order, BrokerOrderReport report) {
		if (order.getStatus() != report.status() && report.isPartialFill(order.getQuantity())) {
			journal.alert(order.getUserId(), order.getPlanId(), order.getId(), "PARTIAL_FILL", order.getRole() + " "
					+ order.getTag() + " filled " + report.filledQuantity() + " of " + order.getQuantity()
					+ " before it was " + report.status() + ": those units are open at the broker. Check them there.");
		}
	}

	/** Moves the order if allowed, then what that means for its plan. */
	private void apply(BrokerOrder order, OrderStatus next, BigDecimal price, String brokerStatus, String message) {
		OrderStatus before = order.getStatus();
		if (before == next) {
			return; // a repeated update
		}
		Instant now = clock.instant();
		if (!order.moveTo(next, price, brokerStatus, message, now)) {
			String detail = "Broker reports " + next + " for " + order.getRole() + " " + order.getTag()
					+ ", but it is already " + before + "; kept " + before + ".";
			if (next == OrderStatus.FILLED) {
				detail += " A position may exist at the broker: check it there.";
			}
			journal.alert(order.getUserId(), order.getPlanId(), order.getId(), "UPDATE_REFUSED", detail);
			return;
		}
		journal.order(order, "ORDER_" + next, describe(order, message));
		if (next == OrderStatus.OPEN) {
			afterOpen(order);
			return;
		}
		TradePlan plan = plans.findById(order.getPlanId()).orElseThrow();
		if (order.getRole() == OrderRole.ENTRY) {
			onEntry(plan, order);
		} else {
			onExitSide(plan, order);
		}
	}

	private void onEntry(TradePlan plan, BrokerOrder entry) {
		Instant now = clock.instant();
		if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
			if (entry.getStatus() == OrderStatus.FILLED) {
				journal.alert(plan.getUserId(), plan.getId(), entry.getId(), "ENTRY_FILLED_LATE", "The entry filled but"
						+ " the plan is already " + plan.getStatus() + ": a position may exist at the broker.");
			}
			return;
		}
		switch (entry.getStatus()) {
			case FILLED -> {
				plan.entryFilled(entry.getFillPrice(), now);
				journal.plan(plan, "POSITION_OPENED", "Open at " + entry.getFillPrice() + ".", entry.getFillPrice());
				OrderSide closing = entry.getSide().opposite();
				newOrder(plan, OrderRole.STOP, closing, OrderType.SL_M, null, plan.getStopPrice());
				newOrder(plan, OrderRole.TARGET, closing, OrderType.LIMIT, plan.getTargetPrice(), null);
			}
			case CANCELLED -> {
				plan.cancel(now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_CANCELLED", "Cancelled before the entry filled.");
			}
			case REJECTED -> {
				plan.failed(entry.getStatusMessage(), now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_FAILED", "The entry did not reach the market: " + entry.getStatusMessage());
			}
			default -> {
				// not reached: OPEN is handled before
			}
		}
	}

	private void onExitSide(TradePlan plan, BrokerOrder order) {
		Instant now = clock.instant();
		if (order.getStatus() == OrderStatus.FILLED) {
			if (plan.getStatus() != PlanStatus.OPEN) {
				journal.alert(plan.getUserId(), plan.getId(), order.getId(), "EXTRA_FILL", order.getRole()
						+ " filled but the position is already " + plan.getStatus()
						+ ": it may be reversed at the broker; check it there.");
				return;
			}
			ExitReason why = switch (order.getRole()) {
				case STOP -> ExitReason.STOP;
				case TARGET -> ExitReason.TARGET;
				default -> plan.getExitRequestedWhy() != null ? plan.getExitRequestedWhy() : ExitReason.MANUAL;
			};
			BigDecimal pnl = plan.close(order.getFillPrice(), why, now);
			release(plan, pnl);
			journal.plan(plan, "POSITION_CLOSED", why + " at " + order.getFillPrice() + ", profit " + pnl + ".",
					order.getFillPrice());
			live(plan, EnumSet.allOf(OrderRole.class)).forEach(this::requestCancel);
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return; // the other leg of a closed position, gone as asked
		}
		if (order.getStatus() == OrderStatus.REJECTED) {
			switch (order.getRole()) {
				case STOP -> {
					journal.alert(plan.getUserId(), plan.getId(), order.getId(), "STOP_REJECTED", "The stop was refused ("
							+ order.getStatusMessage() + "): closing the position at market.");
					startExit(plan, ExitReason.NO_STOP);
				}
				case TARGET -> journal.alert(plan.getUserId(), plan.getId(), order.getId(), "TARGET_REJECTED",
						"The target was refused (" + order.getStatusMessage() + "); the stop still protects the position.");
				case EXIT -> reprotect(plan, order, "The exit was refused (" + order.getStatusMessage() + ")");
				default -> {
				}
			}
			return;
		}
		// CANCELLED
		if (plan.isExitRequested()) {
			if (order.getRole() == OrderRole.EXIT) {
				reprotect(plan, order, "The exit was cancelled by the broker");
			} else {
				exitIfClear(plan);
			}
		} else if (order.getRole() == OrderRole.STOP) {
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), "STOP_CANCELLED",
					"The broker cancelled the stop: closing the position at market.");
			startExit(plan, ExitReason.NO_STOP);
		}
	}

	// ================================================================ exits and cancels

	private void startExit(TradePlan plan, ExitReason why) {
		plan.requestExit(why, clock.instant());
		journal.plan(plan, "EXIT_REQUESTED", why == ExitReason.MANUAL ? "Closing at market." : "Closing at market: " + why
				+ ".");
		live(plan, PROTECTIVE).forEach(this::requestCancel);
		exitIfClear(plan);
	}

	/** Sends the exit once no stop or target can still fill (so the position is never closed twice). */
	private void exitIfClear(TradePlan plan) {
		if (!live(plan, PROTECTIVE).isEmpty()) {
			return;
		}
		boolean exitSent = orders.findByPlanIdOrderById(plan.getId()).stream()
				.anyMatch(o -> o.getRole() == OrderRole.EXIT
						&& (LIVE.contains(o.getStatus()) || o.getStatus() == OrderStatus.FILLED));
		if (!exitSent) {
			newOrder(plan, OrderRole.EXIT, plan.entrySide().opposite(), OrderType.MARKET, null, null);
		}
	}

	/** The exit failed: the position is still open, so its stop and target go back. */
	private void reprotect(TradePlan plan, BrokerOrder exit, String what) {
		journal.alert(plan.getUserId(), plan.getId(), exit.getId(), "EXIT_FAILED",
				what + "; the position is still open. Its stop and target are placed again.");
		plan.exitFailed(clock.instant());
		OrderSide closing = plan.entrySide().opposite();
		newOrder(plan, OrderRole.STOP, closing, OrderType.SL_M, null, plan.getStopPrice());
		newOrder(plan, OrderRole.TARGET, closing, OrderType.LIMIT, plan.getTargetPrice(), null);
	}

	private void requestCancel(BrokerOrder order) {
		if (order.getCancelRequestedAt() != null) {
			return;
		}
		order.cancelRequested(clock.instant());
		journal.order(order, "CANCEL_REQUESTED", order.getRole() + " " + order.getTag() + ": cancel asked for.");
		afterOpen(order);
	}

	/** An open order with a cancel waiting (asked for while its send was unsettled) is cancelled now. */
	private void afterOpen(BrokerOrder order) {
		if (order.getStatus() == OrderStatus.OPEN && order.getCancelRequestedAt() != null
				&& order.getBrokerOrderId() != null) {
			long id = order.getId();
			later(() -> sendCancel(id));
		}
	}

	// ================================================================ lookups

	private void lookupNow(long orderId, boolean startup) {
		BrokerOrder snapshot = inTransaction(() -> orders.findById(orderId).orElse(null));
		if (snapshot == null || !(snapshot.getStatus() == OrderStatus.PENDING_SEND
				|| snapshot.getStatus() == OrderStatus.UNKNOWN
				|| (snapshot.getStatus() == OrderStatus.OPEN && snapshot.getCancelRequestedAt() != null))) {
			return;
		}
		Optional<BrokerOrderReport> found;
		try {
			BrokerAdapter adapter = brokers.find(snapshot.getBrokerCode())
					.orElseThrow(() -> new IllegalStateException("No adapter for " + snapshot.getBrokerCode()));
			found = adapter.findByTag(snapshot.getUserId(), snapshot.getTag());
		} catch (RuntimeException e) {
			log.warn("Lookup of order {} by tag failed: {}", snapshot.getTag(), e.toString());
			inTransaction(() -> {
				BrokerOrder order = lockedOrder(orderId);
				order.lookedUp(clock.instant());
				order.lookupAt(clock.instant().plus(LOOKUP_RETRY), clock.instant());
				if (Duration.between(base(order), clock.instant()).compareTo(Duration.ofSeconds(60)) > 0) {
					journal.alert(order.getUserId(), order.getPlanId(), order.getId(), "LOOKUP_FAILED", "Order "
							+ order.getTag() + " is " + order.getStatus() + " and the broker cannot be asked: " + e.getMessage());
				}
				return null;
			});
			return;
		}
		inTransaction(() -> {
			BrokerOrder order = lockedOrder(orderId);
			Instant now = clock.instant();
			order.lookedUp(now);
			if (found.isPresent()) {
				BrokerOrderReport report = found.get();
				order.knownAs(report.brokerOrderId(), now);
				if (order.getStatus() == OrderStatus.OPEN && report.status() == OrderStatus.OPEN) {
					// Our cancel did not arrive and the order is still there: asking again is safe.
					order.cancelRequestedAgain(now);
					afterOpen(order);
				} else {
					alertPartialFill(order, report);
					apply(order, report.status(), report.fillPrice(), report.brokerStatus(), report.message());
				}
				return null;
			}
			if (order.getStatus() == OrderStatus.OPEN) {
				journal.alert(order.getUserId(), order.getPlanId(), order.getId(), "ORDER_MISSING",
						"The broker accepted " + order.getTag() + " but no longer lists it.");
				return null;
			}
			boolean certain = startup || order.getStatus() == OrderStatus.PENDING_SEND
					|| order.getLookups() >= LOOKUPS.size();
			if (!certain) {
				order.lookupAt(base(order).plus(LOOKUPS.get(order.getLookups())), now);
				return null;
			}
			neverArrived(order);
			return null;
		});
	}

	/** The broker confirms it has no such order: the send never arrived. */
	private void neverArrived(BrokerOrder order) {
		Instant now = clock.instant();
		order.moveTo(OrderStatus.REJECTED, null, "NOT_FOUND", "The broker has no order with tag " + order.getTag()
				+ ": the send never arrived.", now);
		journal.order(order, "ORDER_NOT_FOUND", order.getRole() + " " + order.getTag() + " never reached the broker.");
		TradePlan plan = plans.findById(order.getPlanId()).orElseThrow();
		if (order.getRole() == OrderRole.ENTRY) {
			onEntry(plan, order);
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		boolean wanted = order.getRole() == OrderRole.EXIT ? plan.isExitRequested() : !plan.isExitRequested();
		if (wanted) {
			// Confirmed absent, so sending a new one cannot double it.
			journal.plan(plan, "ORDER_REPLACED", order.getRole() + " sent again: the first never arrived.");
			newOrder(plan, order.getRole(), order.getSide(), order.getType(), order.getLimitPrice(),
					order.getTriggerPrice());
		} else if (plan.isExitRequested()) {
			exitIfClear(plan);
		}
	}

	// ================================================================ helpers

	private List<BrokerOrder> live(TradePlan plan, Set<OrderRole> roles) {
		return orders.findByPlanIdAndStatusIn(plan.getId(), LIVE).stream().filter(o -> roles.contains(o.getRole()))
				.toList();
	}

	/** The order, after taking its user's lock (null if it does not exist). */
	private BrokerOrder lockedOrder(long orderId) {
		Long userId = orders.userIdOf(orderId).orElse(null);
		if (userId == null) {
			return null;
		}
		accounts.locked(userId);
		return orders.findById(orderId).orElseThrow();
	}

	private TradePlan find(long userId, long planId) {
		return plans.findByIdAndUserId(planId, userId)
				.orElseThrow(() -> TradingException.notFound("PLAN_NOT_FOUND", "No plan " + planId));
	}

	private void release(TradePlan plan, BigDecimal pnl) {
		if (isPaper(plan)) {
			accounts.locked(plan.getUserId()).release(plan.getBlockedAmount(), pnl, clock.instant());
		}
	}

	private static boolean isPaper(TradePlan plan) {
		return PaperExchange.CODE.equals(plan.getBrokerCode());
	}

	private static Instant base(BrokerOrder order) {
		return order.getSentAt() != null ? order.getSentAt() : order.getCreatedAt();
	}

	private static String describe(BrokerOrder order, String message) {
		String what = order.getRole() + " " + order.getSide() + " " + order.getQuantity();
		return switch (order.getStatus()) {
			case FILLED -> what + " filled at " + order.getFillPrice() + ".";
			case CANCELLED -> what + " cancelled.";
			case REJECTED -> what + " refused: " + message;
			case OPEN -> what + " open at the broker.";
			default -> what + " " + order.getStatus() + ".";
		};
	}

	/**
	 * Inside a caller's transaction, "stored before sent" would silently break: the order would not
	 * be committed when the broker is called. So that is refused outright.
	 */
	private static void requireNoTransaction() {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("Order work must not run inside a transaction: orders are committed before"
					+ " they are sent");
		}
	}

	private void requireReady() {
		if (!ready) {
			throw TradingException.unavailable("STARTING", "Orders are being checked with the brokers after a restart;"
					+ " try again in a few seconds.");
		}
	}
}
