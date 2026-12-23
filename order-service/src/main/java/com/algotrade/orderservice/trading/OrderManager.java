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
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.broker.CancelRequest;
import com.algotrade.orderservice.broker.ConvertRequest;
import com.algotrade.orderservice.broker.ModifyRequest;
import com.algotrade.orderservice.broker.OrderOptions;
import com.algotrade.orderservice.broker.Variety;
import com.algotrade.orderservice.broker.BrokerAdapter;
import com.algotrade.orderservice.broker.BrokerOrderReport;
import com.algotrade.orderservice.broker.Brokers;
import com.algotrade.orderservice.broker.ErrorCategory;
import com.algotrade.orderservice.broker.GttBroker;
import com.algotrade.orderservice.broker.GttReport;
import com.algotrade.orderservice.broker.GttRequest;
import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.config.GttProperties;
import com.algotrade.orderservice.broker.OrderRequest;
import com.algotrade.orderservice.broker.OrderUpdateListener;
import com.algotrade.orderservice.broker.SendResult;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.charges.ChargeAdjustment;
import com.algotrade.orderservice.charges.ChargesService;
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
 *   <li><b>GTTs the same way.</b> A GTT (a plan's entry waiting at Zerodha, or an overnight
 *       position's stop and target as one two-leg GTT) is stored before it is sent and never re-sent
 *       blindly; with no tag, it is found by what it is. When it fires, the order it placed is ours
 *       by the broker's order id.</li>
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
	private static final Set<OrderChange.State> CHANGING = EnumSet.of(OrderChange.State.SENT,
			OrderChange.State.ACCEPTED, OrderChange.State.UNKNOWN);
	private static final Set<GttTrigger.State> LIVE_GTT = EnumSet.of(GttTrigger.State.PENDING_SEND,
			GttTrigger.State.UNKNOWN, GttTrigger.State.ACTIVE);
	/** A delete not confirmed after this is sent again (deletes repeat harmlessly). */
	private static final Duration GTT_DELETE_CONFIRM = Duration.ofSeconds(5);
	private static final java.time.ZoneId MARKET_ZONE = java.time.ZoneId.of("Asia/Kolkata");

	private final Brokers brokers;
	private final TradePlanRepository plans;
	private final BrokerOrderRepository orders;
	private final OrderChangeRepository changes;
	private final GttTriggerRepository gtts;
	private final GttProperties gttSettings;
	private final PaperAccounts accounts;
	private final AccountLocks locks;
	private final Journal journal;
	private final Clock clock;
	private final TransactionTemplate transactions;
	private final ChargesService charges;

	private final ThreadLocal<Deque<Runnable>> queue = new ThreadLocal<>();
	private final ThreadLocal<List<Runnable>> staged = new ThreadLocal<>();
	private volatile boolean ready;
	/** GTTs with a change on its way (one at a time; the broker's GTT is then read to settle it). */
	private final Set<String> gttChanging = ConcurrentHashMap.newKeySet();

	public OrderManager(Brokers brokers, TradePlanRepository plans, BrokerOrderRepository orders,
			OrderChangeRepository changes, GttTriggerRepository gtts, GttProperties gttSettings, PaperAccounts accounts,
			AccountLocks locks, Journal journal, Clock clock, TransactionTemplate transactions, ChargesService charges) {
		this.charges = charges;
		this.brokers = brokers;
		this.changes = changes;
		this.gtts = gtts;
		this.gttSettings = gttSettings;
		this.plans = plans;
		this.orders = orders;
		this.accounts = accounts;
		this.locks = locks;
		this.journal = journal;
		this.clock = clock;
		this.transactions = transactions;
	}

	// ================================================================ requests from traders

	/**
	 * Decides and stores a plan; an approved plan sets its money aside and sends its entry.
	 *
	 * @param clientKey the client's idempotency key: a plan already made with it is returned instead
	 * @param decider   the discipline engine's decision, made with the user's account locked (given the paper
	 *                  account on paper, null on a live broker)
	 * @return the plan's id
	 */
	public long submit(long userId, PlanRequest request, String clientKey, Function<PaperAccount, Decision> decider) {
		return submit(userId, request, clientKey, null, null, decider);
	}

	/**
	 * @param judgedPrice the last price the plan is decided at (a GTT entry is sent with it), or null
	 * @param tickSize    the instrument's tick (a GTT stop's limit is rounded to it), or null
	 */
	public long submit(long userId, PlanRequest request, String clientKey, BigDecimal judgedPrice, BigDecimal tickSize,
			Function<PaperAccount, Decision> decider) {
		TradingMode mode = TradingMode.of(request.brokerCode());
		// Binds the plan's side, or refuses when the other side is bound: a plan never crosses over.
		return ModeContext.call(mode, () -> drive(() -> {
			locks.lock(userId);
			PaperAccount account = mode == TradingMode.PAPER ? accounts.locked(userId) : null;
			if (clientKey != null) {
				Optional<TradePlan> seen = plans.findByUserIdAndClientKey(userId, clientKey);
				if (seen.isPresent()) {
					return seen.get().getId();
				}
			}
			requireReady();
			Decision decision = decider.apply(account);
			Instant now = clock.instant();
			TradePlan decided = TradePlan.decided(userId, request, decision, clientKey, now);
			decided.marketAt(judgedPrice, tickSize);
			TradePlan plan = plans.save(decided);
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
			if (plan.isGttEntry()) {
				if (judgedPrice == null) {
					throw new IllegalStateException("A GTT entry needs the last price it was decided at");
				}
				newGtt(plan, GttTrigger.entry(plan, judgedPrice, now));
				return plan.getId();
			}
			OrderType type = plan.getEntryType() == EntryType.MARKET ? OrderType.MARKET : OrderType.LIMIT;
			newOrder(plan, OrderRole.ENTRY, plan.entrySide(), type, plan.getEntryPrice(), null, plan.entryOptions());
			return plan.getId();
		}));
	}

	/** Closes an open position: its stop and target are cancelled first, then the exit goes at market. */
	public void exit(long userId, long planId) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			startExit(find(userId, planId), ExitReason.MANUAL);
			return null;
		});
	}

	/**
	 * An intraday plan's time is up (AlgoTrade's exit before the broker's square-off): an open position
	 * is closed at market (stop and target cancelled first), a waiting entry is cancelled. Does nothing
	 * when that is already under way or the plan has moved on.
	 *
	 * @return whether anything was started
	 */
	public boolean squareOff(long userId, long planId) {
		return drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.getStatus() == PlanStatus.OPEN && !plan.isExitRequested()) {
				if (plan.isConvertSent()) {
					return false; // the broker may have re-booked it already: its answer is waited for
				}
				startExit(plan, ExitReason.SQUARE_OFF);
				return true;
			}
			if (plan.getStatus() == PlanStatus.PENDING_ENTRY) {
				List<BrokerOrder> entries = live(plan, EnumSet.of(OrderRole.ENTRY)).stream()
						.filter(o -> o.getCancelRequestedAt() == null).toList();
				if (entries.isEmpty()) {
					return false;
				}
				journal.plan(plan, "CANCEL_REQUESTED", "Intraday entry cancelled: its time is up before the square-off.");
				entries.forEach(this::requestCancel);
				return true;
			}
			return false;
		});
	}

	/**
	 * Converts an open position to another product (MIS to CNC or NRML to hold it overnight, or back).
	 * Its stop and target come off first, so none is left working in the old product; the conversion
	 * goes once they are gone, and they are placed again in the new product when it is done (or in the
	 * old one if the broker refuses). An unanswered conversion is never re-sent: the broker's positions
	 * tell whether it happened. Checking that the conversion is allowed is the caller's.
	 */
	public void convert(long userId, long planId, Product to) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (!changes.findByPlanIdAndStateIn(planId, CHANGING).isEmpty()
					|| gtts.findByPlanIdOrderById(planId).stream().anyMatch(g -> gttChanging.contains(gttKey(g)))) {
				throw TradingException.conflict("CHANGE_IN_PROGRESS", "A change of this plan is still on its way to the"
						+ " broker; wait for it.");
			}
			if (live(plan, PROTECTIVE).stream().anyMatch(o -> o.getGttId() != null)) {
				throw TradingException.conflict("GTT_FIRED", "The stop and target GTT has fired and its order is working;"
						+ " the position cannot be converted now.");
			}
			Product from = plan.getProduct();
			plan.requestConvert(to, clock.instant());
			journal.plan(plan, "CONVERT_REQUESTED", "Converting " + from + " to " + to + ": the stop and target come off"
					+ " first and go back in " + to + ".");
			live(plan, PROTECTIVE).forEach(this::requestCancel);
			liveGtts(plan).forEach(this::requestGttDelete);
			convertIfClear(plan);
			return null;
		});
	}

	/**
	 * Settles a conversion sent with no answer: the broker's positions show whether it happened.
	 * Called by the {@link Reconciler}; with {@code startup}, not finding it there is final.
	 */
	public void verifyConvert(long planId, boolean startup) {
		if (queue.get() != null) {
			queue.get().add(() -> verifyConvertNow(planId, startup));
			return;
		}
		runQueued(() -> verifyConvertNow(planId, startup));
	}

	/** A conversion asked for before a restart and not sent yet goes on (on start-up). */
	public void resumeConvert(long planId) {
		Runnable task = () -> inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan != null && plan.getStatus() == PlanStatus.OPEN && plan.isConvertRequested()
					&& !plan.isConvertSent()) {
				live(plan, PROTECTIVE).forEach(this::requestCancel);
				liveGtts(plan).forEach(this::requestGttDelete);
				convertIfClear(plan);
			}
			return null;
		});
		if (queue.get() != null) {
			queue.get().add(task);
			return;
		}
		runQueued(task);
	}

	/** Cancels a plan still waiting for its entry; it becomes CANCELLED when the broker confirms. */
	public void cancel(long userId, long planId) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				throw TradingException.conflict("NOT_PENDING",
						"Only a plan waiting for its entry can be cancelled; this one is " + plan.getStatus() + ".");
			}
			journal.plan(plan, "CANCEL_REQUESTED", "Cancel asked for.");
			live(plan, EnumSet.of(OrderRole.ENTRY)).forEach(this::requestCancel);
			liveGtts(plan).forEach(this::requestGttDelete);
			return null;
		});
	}

	/**
	 * New prices for a plan (null: unchanged), reviewed with the user's account locked. While the
	 * entry waits, a new stop or target only changes the plan (they are placed when it fills); a new
	 * limit changes the entry order at the broker. Once open, the stop and target orders change at the
	 * broker. Each order's change is a row of its own ({@link OrderChange}); the plan takes its new
	 * prices only when the broker shows them. The same {@code clientKey} again changes nothing.
	 *
	 * @param reviewer the engine's checks of the change against the plan as it is now
	 */
	public void change(long userId, long planId, BigDecimal entry, BigDecimal stop, BigDecimal target, String clientKey,
			Function<TradePlan, List<Check>> reviewer) {
		change(userId, planId, entry, stop, target, clientKey, null, reviewer);
	}

	/**
	 * @param lastPrice the instrument's last price, sent with a changed GTT (null: the one it was sent with)
	 */
	public void change(long userId, long planId, BigDecimal entry, BigDecimal stop, BigDecimal target, String clientKey,
			BigDecimal lastPrice, Function<TradePlan, List<Check>> reviewer) {
		drive(() -> {
			locks.lock(userId);
			if (!changes.findByUserIdAndClientKey(userId, clientKey).isEmpty()) {
				return null;
			}
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.isExitRequested()
					|| (plan.getStatus() != PlanStatus.PENDING_ENTRY && plan.getStatus() != PlanStatus.OPEN)) {
				throw TradingException.conflict("NOT_CHANGEABLE", "Only a waiting or open plan can be changed; this one is "
						+ (plan.isExitRequested() ? "being closed" : plan.getStatus()) + ".");
			}
			if (plan.isConvertRequested()) {
				throw TradingException.conflict("CONVERT_IN_PROGRESS", "The position is being converted to "
						+ plan.getConvertTo() + "; its stop and target can change once that is done.");
			}
			if (!changes.findByPlanIdAndStateIn(planId, CHANGING).isEmpty()
					|| gtts.findByPlanIdOrderById(planId).stream().anyMatch(g -> gttChanging.contains(gttKey(g)))) {
				throw TradingException.conflict("CHANGE_IN_PROGRESS", "A change of this plan is still on its way to the"
						+ " broker; wait for it.");
			}
			boolean entryChanged = entry != null && plan.getEntryType() == EntryType.LIMIT
					&& plan.getEntryPrice().compareTo(entry) != 0;
			boolean stopChanged = stop != null && plan.getStopPrice().compareTo(stop) != 0;
			boolean targetChanged = target != null && plan.getTargetPrice().compareTo(target) != 0;
			if (entry != null && plan.getStatus() == PlanStatus.OPEN) {
				throw TradingException.invalid("ENTRY_FILLED", "The entry has filled: only the stop and target can change.");
			}
			if (entry != null && plan.getEntryType() == EntryType.MARKET) {
				throw TradingException.invalid("MARKET_ENTRY", "A market entry has no price to change.");
			}
			if (!entryChanged && !stopChanged && !targetChanged) {
				throw TradingException.invalid("NOTHING_TO_CHANGE", "These are the prices the plan already has.");
			}
			List<Check> failed = reviewer.apply(plan).stream().filter(c -> !c.passed()).toList();
			if (!failed.isEmpty()) {
				throw TradingException.conflict("CHANGE_REFUSED",
						failed.stream().map(Check::message).collect(Collectors.joining(" ")));
			}
			Instant now = clock.instant();
			BigDecimal newStop = stopChanged ? stop : null;
			BigDecimal newTarget = targetChanged ? target : null;
			if (plan.getStatus() == PlanStatus.PENDING_ENTRY && plan.isGttEntry()) {
				if (!entryChanged) {
					changePlan(plan, null, newStop, newTarget, now);
				} else {
					startGttChange(plan, changeableGtt(plan, GttTrigger.Role.ENTRY), entry, newStop, newTarget, lastPrice);
				}
				return null;
			}
			if (plan.getStatus() == PlanStatus.OPEN
					&& orders.findByPlanIdAndStatusIn(planId, LIVE).stream().anyMatch(o -> o.getGttId() != null)) {
				throw TradingException.conflict("GTT_FIRED", "The GTT has fired and its order is at the exchange;"
						+ " it cannot be changed now. Exit instead if needed.");
			}
			if (plan.getStatus() == PlanStatus.OPEN && hasGttProtection(plan)) {
				startGttChange(plan, changeableGtt(plan, GttTrigger.Role.PROTECT), null, newStop, newTarget, lastPrice);
				return null;
			}
			if (plan.getStatus() == PlanStatus.PENDING_ENTRY) {
				if (!entryChanged) {
					changePlan(plan, null, newStop, newTarget, now); // placed with these prices when the entry fills
				} else {
					startChange(modifiable(plan, OrderRole.ENTRY), clientKey, entry, null, entry, newStop, newTarget, now);
				}
				return null;
			}
			// Both orders must be changeable before either is sent.
			BrokerOrder stopOrder = stopChanged ? modifiable(plan, OrderRole.STOP) : null;
			BrokerOrder targetOrder = targetChanged ? modifiable(plan, OrderRole.TARGET) : null;
			if (stopOrder != null) {
				startChange(stopOrder, clientKey, null, stop, null, stop, null, now);
			}
			if (targetOrder != null) {
				startChange(targetOrder, clientKey, target, null, null, null, target, now);
			}
			return null;
		});
	}

	/**
	 * Settles a change whose outcome is not known (accepted but not yet seen, no answer, or cut
	 * short) by reading the order from the broker. Called by the {@link Reconciler}.
	 */
	public void verifyChange(long changeId) {
		if (queue.get() != null) {
			queue.get().add(() -> verifyNow(changeId));
			return;
		}
		runQueued(() -> verifyNow(changeId));
	}

	/**
	 * The kill switch: cancels every entry still waiting, for one user on the bound side (at one broker,
	 * or at every broker when {@code brokerCode} is null). Positions keep their stops.
	 */
	public int cancelWaitingEntries(long userId, String brokerCode, String why) {
		ModeContext.require();
		return drive(() -> {
			locks.lock(userId);
			List<TradePlan> waiting = plans.findByUserIdAndStatus(userId, PlanStatus.PENDING_ENTRY).stream()
					.filter(p -> brokerCode == null || brokerCode.equals(p.getBrokerCode())).toList();
			for (TradePlan plan : waiting) {
				journal.plan(plan, "KILL_SWITCH", "Waiting entry cancelled: " + why);
				live(plan, EnumSet.of(OrderRole.ENTRY)).forEach(this::requestCancel);
				liveGtts(plan).forEach(this::requestGttDelete);
			}
			return waiting.size();
		});
	}

	/** Users with entries still waiting on the bound side (for the platform kill switch). */
	public List<Long> usersWithWaitingEntries() {
		ModeContext.require();
		return plans.findByStatus(PlanStatus.PENDING_ENTRY).stream().map(TradePlan::getUserId).distinct().toList();
	}

	// ================================================================ from brokers

	/** A broker's update (fill, cancel, reject), in any order and possibly repeated. */
	@Override
	public void onUpdate(String brokerCode, long userId, BrokerOrderReport report) {
		// The broker's side: a paper fill is applied to paper's tables, a Zerodha one to live's; one
		// reported while the other side is bound is refused.
		ModeContext.run(TradingMode.of(brokerCode), () -> {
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
		});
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
			BigDecimal trigger, OrderOptions options) {
		BrokerOrder order = orders.save(BrokerOrder.pending(plan, role, side, type, limit, trigger, options,
				clock.instant()));
		journal.order(order, "ORDER_CREATED", role + " " + side + " " + order.getQuantity() + " " + type
				+ " " + describe(options)
				+ (limit != null ? " limit " + limit : "") + (trigger != null ? " trigger " + trigger : "")
				+ ", tag " + order.getTag() + ".");
		long id = order.getId();
		later(() -> send(id));
		return order;
	}

	/** "CNC DAY", "MIS AMO IOC", "CNC ICEBERG 5 legs TTL 30 min": for the journal. */
	static String describe(OrderOptions o) {
		StringBuilder text = new StringBuilder(o.product().name());
		if (o.variety() != Variety.REGULAR) {
			text.append(' ').append(o.variety());
		}
		if (o.icebergLegs() != null) {
			text.append(' ').append(o.icebergLegs()).append(" legs");
		}
		text.append(' ').append(o.validity());
		if (o.validityMinutes() != null) {
			text.append(' ').append(o.validityMinutes()).append(" min");
		}
		return text.toString();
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
				order.getSide(), order.getType(), order.getQuantity(), order.getLimitPrice(), order.getTriggerPrice(),
				order.options());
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
		SendResult result = call(order.getBrokerCode(), adapter -> adapter.cancel(new CancelRequest(order.getUserId(),
				order.getBrokerOrderId(), order.getVariety(), order.getBrokerStatus())));
		if (result instanceof SendResult.Rejected) {
			// Usually: it filled or was cancelled a moment ago. The broker's book says which.
			lookupNow(orderId, false);
		}
		// Accepted: the CANCELLED update follows. Unknown: the reconciler asks again after a while.
	}

	// ================================================================ changing orders

	/** The live order of {@code role}, if it can be changed now. */
	private BrokerOrder modifiable(TradePlan plan, OrderRole role) {
		String what = role.name().toLowerCase(java.util.Locale.ROOT);
		BrokerOrder order = live(plan, EnumSet.of(role)).stream().findFirst().orElse(null);
		if (order == null || order.getStatus() != OrderStatus.OPEN || order.getBrokerOrderId() == null) {
			throw TradingException.conflict("ORDER_NOT_SETTLED", "The " + what + " order is not open at the broker yet;"
					+ " try again in a moment.");
		}
		if (order.getCancelRequestedAt() != null) {
			throw TradingException.conflict("ORDER_CANCELLING", "The " + what + " order is being cancelled.");
		}
		if (order.getVariety() == Variety.ICEBERG) {
			throw TradingException.conflict("ICEBERG_NOT_CHANGEABLE", "An iceberg entry cannot be changed: its legs are"
					+ " separate orders at the exchange. Cancel it and plan again.");
		}
		if (order.getModifyCount() >= BrokerOrder.MAX_MODIFICATIONS) {
			throw TradingException.conflict("MODIFY_LIMIT", "The " + what + " order has been changed "
					+ BrokerOrder.MAX_MODIFICATIONS + " times, the most the broker allows."
					+ (role == OrderRole.ENTRY ? " Cancel the plan and plan again." : ""));
		}
		return order;
	}

	private void startChange(BrokerOrder order, String clientKey, BigDecimal limit, BigDecimal trigger,
			BigDecimal planEntry, BigDecimal planStop, BigDecimal planTarget, Instant now) {
		OrderChange change = changes.save(OrderChange.of(order, clientKey, limit, trigger, planEntry, planStop,
				planTarget, now));
		order.changeRequested(now);
		journal.order(order, "CHANGE_REQUESTED", order.getRole() + " " + order.getTag() + " to "
				+ (limit != null ? "price " + limit : "trigger " + trigger) + ".");
		long id = change.getId();
		later(() -> sendModify(id));
	}

	private void sendModify(long changeId) {
		record Sending(String brokerCode, ModifyRequest request) {}
		Sending sending = inTransaction(() -> {
			OrderChange change = lockedChange(changeId);
			if (change == null || change.getState() != OrderChange.State.SENT) {
				return null;
			}
			BrokerOrder order = orders.findById(change.getOrderId()).orElseThrow();
			if (order.getStatus() != OrderStatus.OPEN) {
				changeFailed(change, order, "The order is " + order.getStatus() + " now.");
				return null;
			}
			return new Sending(order.getBrokerCode(), new ModifyRequest(order.getUserId(), order.getBrokerOrderId(),
					order.getVariety(), order.getBrokerStatus(), order.getType(), order.getQuantity(),
					change.getNewLimitPrice() != null ? change.getNewLimitPrice() : order.getLimitPrice(),
					change.getNewTriggerPrice() != null ? change.getNewTriggerPrice() : order.getTriggerPrice()));
		});
		if (sending == null) {
			return;
		}
		SendResult result = call(sending.brokerCode(), adapter -> adapter.modify(sending.request()));
		inTransaction(() -> {
			OrderChange change = lockedChange(changeId);
			BrokerOrder order = orders.findById(change.getOrderId()).orElseThrow();
			Instant now = clock.instant();
			switch (result) {
				case SendResult.Accepted _ -> {
					order.modifySent(now);
					change.accepted(now);
					journal.order(order, "CHANGE_ACCEPTED", order.getRole() + " " + order.getTag()
							+ ": the broker took the change; waiting to see it in its order book.");
					later(() -> verifyNow(changeId));
				}
				case SendResult.Rejected rejected -> changeFailed(change, order, rejected.message());
				case SendResult.Unknown unknown -> {
					order.modifySent(now);
					change.unknown(unknown.detail(), change.getCreatedAt().plus(LOOKUPS.getFirst()), now);
					journal.order(order, "CHANGE_UNKNOWN", "No answer from the broker to the change of " + order.getTag()
							+ " (" + unknown.detail() + "); checking its order book, never re-sending.");
				}
			}
			return null;
		});
	}

	private void verifyNow(long changeId) {
		OrderChange snapshot = inTransaction(() -> changes.findById(changeId).orElse(null));
		if (snapshot == null || snapshot.getState().isSettled()) {
			return;
		}
		BrokerOrder order0 = inTransaction(() -> orders.findById(snapshot.getOrderId()).orElseThrow());
		Optional<BrokerOrderReport> found;
		try {
			BrokerAdapter adapter = brokers.find(order0.getBrokerCode())
					.orElseThrow(() -> new IllegalStateException("No adapter for " + order0.getBrokerCode()));
			found = adapter.findByTag(order0.getUserId(), order0.getTag());
		} catch (RuntimeException e) {
			log.warn("Checking change {} of order {} failed: {}", changeId, order0.getTag(), e.toString());
			inTransaction(() -> {
				OrderChange change = lockedChange(changeId);
				change.lookedUp(clock.instant().plus(LOOKUP_RETRY), clock.instant());
				return null;
			});
			return;
		}
		inTransaction(() -> {
			OrderChange change = lockedChange(changeId);
			if (change.getState().isSettled()) {
				return null;
			}
			BrokerOrder order = orders.findById(change.getOrderId()).orElseThrow();
			if (found.isPresent()) {
				BrokerOrderReport report = found.get();
				order.knownAs(report.brokerOrderId(), clock.instant());
				if (change.shownIn(report.limitPrice(), report.triggerPrice())) {
					changeDone(change, order); // before the fill below, so a filled entry places the new stop
				}
				alertPartialFill(order, report);
				apply(order, report.status(), report.fillPrice(), report.brokerStatus(), report.message());
				if (change.getState().isSettled()) {
					return null;
				}
				if (report.status() != OrderStatus.OPEN) {
					changeFailed(change, order, "The order was " + report.status() + " before the change applied.");
					return null;
				}
			}
			int looked = change.getLookups();
			if (looked >= LOOKUPS.size()) {
				changeFailed(change, order, found.isEmpty() ? "The broker no longer lists the order."
						: "The broker still shows the old price: the change did not apply.");
				return null;
			}
			change.lookedUp(change.getCreatedAt().plus(LOOKUPS.get(looked)), clock.instant());
			return null;
		});
	}

	/** An update from the broker that shows a change's new prices confirms it. */
	private void confirmChanges(BrokerOrder order, BrokerOrderReport report) {
		if (order.getChangeRequestedAt() == null) {
			return;
		}
		for (OrderChange change : changes.findByOrderIdAndStateIn(order.getId(), CHANGING)) {
			if (change.shownIn(report.limitPrice(), report.triggerPrice())) {
				changeDone(change, order);
			}
		}
	}

	private void changeDone(OrderChange change, BrokerOrder order) {
		Instant now = clock.instant();
		if (change.getState() == OrderChange.State.SENT) {
			order.modifySent(now); // cut short before its answer was stored, yet it arrived
		}
		order.repriced(change.getNewLimitPrice(), change.getNewTriggerPrice(), now);
		change.done(now);
		journal.order(order, "ORDER_CHANGED", order.getRole() + " " + order.getTag() + " now at "
				+ (change.getNewLimitPrice() != null ? "price " + change.getNewLimitPrice()
						: "trigger " + change.getNewTriggerPrice())
				+ " (" + order.getModifyCount() + " of " + BrokerOrder.MAX_MODIFICATIONS + " changes).");
		TradePlan plan = plans.findById(change.getPlanId()).orElseThrow();
		boolean stillFor = order.getRole() == OrderRole.ENTRY ? plan.getStatus() == PlanStatus.PENDING_ENTRY
				: plan.getStatus() == PlanStatus.OPEN;
		if (stillFor) {
			changePlan(plan, change.getPlanEntryPrice(), change.getPlanStopPrice(), change.getPlanTargetPrice(), now);
		} else if (order.getRole() == OrderRole.ENTRY && plan.getStatus() == PlanStatus.OPEN
				&& (change.getPlanStopPrice() != null || change.getPlanTargetPrice() != null)) {
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), "CHANGE_AFTER_FILL", "The entry filled before"
					+ " its change was confirmed: the stop and target stayed at " + plan.getStopPrice() + " and "
					+ plan.getTargetPrice() + ". Change them again if needed.");
		}
	}

	private void changeFailed(OrderChange change, BrokerOrder order, String why) {
		Instant now = clock.instant();
		change.failed(why, now);
		order.changeSettled(now);
		journal.order(order, "CHANGE_FAILED", order.getRole() + " " + order.getTag() + " kept its price: " + why);
	}

	/** The plan takes new prices; paper gives back money no longer set aside. */
	private void changePlan(TradePlan plan, BigDecimal entry, BigDecimal stop, BigDecimal target, Instant now) {
		BigDecimal freed = plan.changePrices(entry, stop, target, now);
		if (isPaper(plan) && freed.signum() > 0) {
			accounts.locked(plan.getUserId()).release(freed, BigDecimal.ZERO, now);
		}
		journal.plan(plan, "PLAN_CHANGED", (plan.getEntryType() == EntryType.LIMIT && plan.getStatus() == PlanStatus.PENDING_ENTRY
				? "Entry " + plan.getEntryPrice() + ", stop " : "Stop ") + plan.getStopPrice() + ", target "
				+ plan.getTargetPrice() + ", risk " + plan.getRiskAmount() + ".");
	}

	/** The change, after taking its user's lock (null if it does not exist). */
	private OrderChange lockedChange(long changeId) {
		Long userId = changes.userIdOf(changeId).orElse(null);
		if (userId == null) {
			return null;
		}
		locks.lock(userId);
		return changes.findById(changeId).orElseThrow();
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
		locks.lock(userId);
		BrokerOrder order = report.tag() == null ? null : orders.findByTag(report.tag()).orElse(null);
		if (order == null && report.brokerOrderId() != null) {
			// No tag of ours: an order a GTT placed, known by the broker's id (or one placed on the broker's site).
			order = orders.findFirstByBrokerCodeAndBrokerOrderId(brokerCode, report.brokerOrderId()).orElse(null);
			if (order == null) {
				// Perhaps a GTT of ours just fired and this is its order: read the user's GTTs now.
				for (GttTrigger gtt : gtts.findByUserIdAndStateIn(userId, EnumSet.of(GttTrigger.State.ACTIVE))) {
					long id = gtt.getId();
					later(() -> checkGttNow(id));
				}
				return;
			}
		}
		if (order == null || order.getUserId() != userId || !order.getBrokerCode().equals(brokerCode)) {
			log.warn("{} update for tag {} that is not ours; ignored", brokerCode, report.tag());
			return;
		}
		order.knownAs(report.brokerOrderId(), clock.instant());
		confirmChanges(order, report); // first: a filled entry then places the new stop and target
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
		if (next == OrderStatus.FILLED) {
			charge(plan, order); // every fill pays, even one that comes too late for its plan
		}
		if (order.getRole() == OrderRole.ENTRY) {
			onEntry(plan, order);
		} else {
			onExitSide(plan, order);
		}
	}

	/**
	 * The fill's brokerage, taxes and fees, worked out once with the rates of now and saved with it
	 * ({@link ChargesService}); added to the plan, and on paper taken from the paper cash, as a broker
	 * takes them from the account. Earlier fills of the scrip that day which this one met (bought and
	 * sold the same day: intraday, not delivery) are corrected on their own plans the same way.
	 */
	private void charge(TradePlan plan, BrokerOrder order) {
		Instant now = clock.instant();
		ChargesService.Recorded recorded = charges.record(order, plan.units());
		BigDecimal total = recorded.total();
		plan.addCharges(total, now);
		pay(plan, total, now);
		journal.plan(plan, "CHARGES", total == null
				? "Charges not recorded for the " + order.getRole() + " fill (see its fill charges)."
				: "Charges " + total + " on the " + order.getRole() + " fill: brokerage, taxes and fees.", total);
		for (ChargeAdjustment a : recorded.adjustments()) {
			TradePlan of = a.getPlanId() == plan.getId() ? plan : plans.findById(a.getPlanId()).orElseThrow();
			of.addCharges(a.getTotal(), now);
			pay(of, a.getTotal(), now);
			journal.plan(of, "CHARGES_ADJUSTED", (a.getTotal() == null
					? "Charges correction not recorded: "
					: "Charges " + (a.getTotal().signum() > 0 ? "+" : "") + a.getTotal() + " on the fill of order "
							+ a.getOrderId() + ": ") + a.getNote(), a.getTotal());
		}
	}

	/** On paper, charges come off the cash (a negative amount, given back, goes on it). */
	private void pay(TradePlan plan, BigDecimal amount, Instant now) {
		if (amount != null && amount.signum() != 0 && isPaper(plan)) {
			accounts.locked(plan.getUserId()).charge(amount, now);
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
				protect(plan, entry.getFillPrice());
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
			if (plan.isConvertRequested()) {
				journal.plan(plan, "CONVERT_DROPPED", "The conversion to " + plan.getConvertTo() + " is dropped: the "
						+ order.getRole() + " filled.");
				plan.convertEnded(now);
			}
			BigDecimal pnl = plan.close(order.getFillPrice(), why, now);
			release(plan, pnl);
			journal.plan(plan, "POSITION_CLOSED", why + " at " + order.getFillPrice() + ", profit " + pnl + ".",
					order.getFillPrice());
			live(plan, EnumSet.allOf(OrderRole.class)).forEach(this::requestCancel);
			liveGtts(plan).forEach(this::requestGttDelete);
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
				case TARGET -> {
					if (order.getGttId() != null && !isProtected(plan)) {
						// The GTT's target leg fired, so its stop leg is gone too.
						journal.alert(plan.getUserId(), plan.getId(), order.getId(), "TARGET_REJECTED", "The order the GTT"
								+ " placed at the target was refused (" + order.getStatusMessage() + "): closing at market.");
						startExit(plan, ExitReason.NO_STOP);
					} else {
						journal.alert(plan.getUserId(), plan.getId(), order.getId(), "TARGET_REJECTED", "The target was"
								+ " refused (" + order.getStatusMessage() + "); the stop still protects the position.");
					}
				}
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
		} else if (plan.isConvertRequested() && PROTECTIVE.contains(order.getRole())) {
			convertIfClear(plan); // taken off for the conversion
		} else if (order.getRole() == OrderRole.STOP) {
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), "STOP_CANCELLED",
					"The broker cancelled the stop: closing the position at market.");
			startExit(plan, ExitReason.NO_STOP);
		} else if (order.getRole() == OrderRole.TARGET && order.getGttId() != null && !isProtected(plan)) {
			// The GTT's target leg fired and its order was cancelled unfilled (the day ended): protect again.
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), "TARGET_CANCELLED", "The broker cancelled the"
					+ " order the GTT placed at the target; the stop and target are placed again.");
			protect(plan, order.getLimitPrice());
		}
	}

	// ================================================================ exits and cancels

	private void startExit(TradePlan plan, ExitReason why) {
		if (plan.isConvertRequested() && !plan.isConvertSent()) {
			journal.plan(plan, "CONVERT_DROPPED", "The conversion to " + plan.getConvertTo() + " is dropped: the"
					+ " position is being closed.");
			plan.convertEnded(clock.instant());
		}
		plan.requestExit(why, clock.instant());
		journal.plan(plan, "EXIT_REQUESTED", switch (why) {
			case MANUAL -> "Closing at market.";
			case SQUARE_OFF -> "Closing at market before the broker squares the intraday position off.";
			default -> "Closing at market: " + why + ".";
		});
		live(plan, PROTECTIVE).forEach(this::requestCancel);
		liveGtts(plan).forEach(this::requestGttDelete);
		exitIfClear(plan);
	}

	/** Sends the exit once no stop or target can still fill (so the position is never closed twice). */
	private void exitIfClear(TradePlan plan) {
		if (plan.isConvertSent()) {
			return; // the exit goes in the product the broker settles on
		}
		if (!live(plan, PROTECTIVE).isEmpty() || !liveGtts(plan).isEmpty()) {
			return;
		}
		boolean exitSent = orders.findByPlanIdOrderById(plan.getId()).stream()
				.anyMatch(o -> o.getRole() == OrderRole.EXIT
						&& (LIVE.contains(o.getStatus()) || o.getStatus() == OrderStatus.FILLED));
		if (!exitSent) {
			newOrder(plan, OrderRole.EXIT, plan.entrySide().opposite(), OrderType.MARKET, null, null, plan.closingOptions());
		}
	}

	/** The exit failed: the position is still open, so its stop and target go back. */
	private void reprotect(TradePlan plan, BrokerOrder exit, String what) {
		journal.alert(plan.getUserId(), plan.getId(), exit.getId(), "EXIT_FAILED",
				what + "; the position is still open. Its stop and target are placed again.");
		plan.exitFailed(clock.instant());
		protect(plan, plan.getEntryFillPrice());
	}

	/**
	 * Protects an open position. Held overnight (not MIS) at a broker with GTTs: one two-leg GTT, so
	 * the stop and target last past today's close. Otherwise, or if that GTT cannot be placed: a stop
	 * (SL-M) and target (LIMIT) order for the day.
	 */
	private void protect(TradePlan plan, BigDecimal lastPrice) {
		if (plan.getProduct() != Product.MIS && gttBroker(plan.getBrokerCode()).isPresent()) {
			newGtt(plan, GttTrigger.protect(plan, lastPrice, gttSettings.stopLimitPercent(), clock.instant()));
			return;
		}
		dayProtection(plan);
	}

	private void dayProtection(TradePlan plan) {
		OrderSide closing = plan.entrySide().opposite();
		newOrder(plan, OrderRole.STOP, closing, OrderType.SL_M, null, plan.getStopPrice(), plan.closingOptions());
		newOrder(plan, OrderRole.TARGET, closing, OrderType.LIMIT, plan.getTargetPrice(), null, plan.closingOptions());
	}

	/** A live stop order, or a GTT that may still be at the broker. */
	private boolean isProtected(TradePlan plan) {
		return !live(plan, EnumSet.of(OrderRole.STOP)).isEmpty() || !liveGtts(plan).isEmpty();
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
			found = snapshot.getGttId() != null && snapshot.getBrokerOrderId() != null
					? adapter.findByBrokerOrderId(snapshot.getUserId(), snapshot.getBrokerOrderId())
					: adapter.findByTag(snapshot.getUserId(), snapshot.getTag());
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
		boolean wanted = order.getRole() == OrderRole.EXIT ? plan.isExitRequested()
				: !plan.isExitRequested() && !plan.isConvertRequested();
		if (plan.isConvertRequested() && !plan.isExitRequested()) {
			convertIfClear(plan);
		} else if (wanted) {
			// Confirmed absent, so sending a new one cannot double it.
			journal.plan(plan, "ORDER_REPLACED", order.getRole() + " sent again: the first never arrived.");
			newOrder(plan, order.getRole(), order.getSide(), order.getType(), order.getLimitPrice(),
					order.getTriggerPrice(), order.options());
		} else if (plan.isExitRequested()) {
			exitIfClear(plan);
		}
	}

	// ================================================================ conversions

	/** Sends the conversion once no stop or target is left at the broker. */
	private void convertIfClear(TradePlan plan) {
		if (!plan.isConvertRequested() || plan.isConvertSent() || plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (!live(plan, PROTECTIVE).isEmpty() || !liveGtts(plan).isEmpty()) {
			return;
		}
		Instant now = clock.instant();
		plan.convertSending(now.plus(LOOKUPS.getFirst()), now);
		journal.plan(plan, "CONVERT_SENT", "Asking the broker to convert " + plan.getProduct() + " to "
				+ plan.getConvertTo() + ".");
		long id = plan.getId();
		later(() -> sendConvert(id));
	}

	private void sendConvert(long planId) {
		ConvertRequest request = inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || !plan.isConvertSent() || plan.getConvertLookups() > 0) {
				return null;
			}
			return new ConvertRequest(plan.getUserId(), plan.getInstrument(), plan.entrySide(), plan.getQuantity(),
					plan.getProduct(), plan.getConvertTo(), openedBeforeToday(plan));
		});
		if (request == null) {
			return;
		}
		TradePlan snapshot = inTransaction(() -> plans.findById(planId).orElseThrow());
		SendResult result = call(snapshot.getBrokerCode(), adapter -> adapter.convert(request));
		inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || !plan.isConvertSent()) {
				return null;
			}
			switch (result) {
				case SendResult.Accepted _ -> convertDone(plan);
				case SendResult.Rejected rejected -> convertFailed(plan, "The broker refused the conversion: "
						+ rejected.message());
				case SendResult.Unknown unknown -> journal.plan(plan, "CONVERT_UNKNOWN", "No answer from the broker for"
						+ " the conversion (" + unknown.detail() + "); its positions will tell, never re-sending.");
			}
			return null;
		});
	}

	private void verifyConvertNow(long planId, boolean startup) {
		TradePlan snapshot = inTransaction(() -> plans.findById(planId).orElse(null));
		if (snapshot == null || !snapshot.isConvertSent()) {
			return;
		}
		Optional<Integer> held;
		try {
			BrokerAdapter adapter = brokers.find(snapshot.getBrokerCode())
					.orElseThrow(() -> new IllegalStateException("No adapter for " + snapshot.getBrokerCode()));
			held = adapter.positionQuantity(snapshot.getUserId(), snapshot.getInstrument(), snapshot.getConvertTo());
		} catch (RuntimeException e) {
			log.warn("Reading positions for plan {} failed: {}", planId, e.toString());
			held = null;
		}
		Optional<Integer> found = held;
		inTransaction(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || !plan.isConvertSent()) {
				return null;
			}
			Instant now = clock.instant();
			if (found == null || found.isEmpty()) {
				plan.convertCheckAt(now.plus(LOOKUP_RETRY), now);
				if (Duration.between(plan.getConvertSentAt(), now).compareTo(Duration.ofSeconds(60)) > 0) {
					journal.alert(plan.getUserId(), plan.getId(), null, "CONVERT_UNCERTAIN", "Whether the conversion to "
							+ plan.getConvertTo() + " happened cannot be read from the broker; the position has no stop"
							+ " or target meanwhile. Check it on the broker's site.");
				}
				return null;
			}
			int signed = plan.entrySide() == OrderSide.BUY ? found.get() : -found.get();
			if (signed >= plan.getQuantity()) {
				convertDone(plan);
				return null;
			}
			boolean certain = startup || plan.getConvertLookups() + 1 >= LOOKUPS.size();
			if (!certain) {
				plan.convertLookedUp(plan.getConvertSentAt().plus(LOOKUPS.get(plan.getConvertLookups() + 1)), now);
				return null;
			}
			convertFailed(plan, "The broker shows no " + plan.getConvertTo() + " position: the conversion did not"
					+ " happen.");
			return null;
		});
	}

	private void convertDone(TradePlan plan) {
		Product from = plan.getProduct();
		plan.converted(clock.instant());
		journal.plan(plan, "CONVERTED", "Converted from " + from + " to " + plan.getProduct() + ".");
		afterConvert(plan);
	}

	private void convertFailed(TradePlan plan, String why) {
		plan.convertEnded(clock.instant());
		journal.alert(plan.getUserId(), plan.getId(), null, "CONVERT_FAILED", (why.endsWith(".") ? why : why + ".") + " The stop and target go back in "
				+ plan.getProduct() + ".");
		afterConvert(plan);
	}

	/** The conversion settled: the position is protected again, or closed if that was asked meanwhile. */
	private void afterConvert(TradePlan plan) {
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (plan.isExitRequested()) {
			exitIfClear(plan);
		} else {
			protect(plan, plan.getEntryFillPrice());
		}
	}

	/** Zerodha books a position held from an earlier day as "overnight". */
	private boolean openedBeforeToday(TradePlan plan) {
		Instant midnight = clock.instant().atZone(MARKET_ZONE).toLocalDate().atStartOfDay(MARKET_ZONE).toInstant();
		return plan.getEntryFilledAt() != null && plan.getEntryFilledAt().isBefore(midnight);
	}

	/** The plan, after taking its user's lock (null if it does not exist). */
	private TradePlan lockedPlan(long planId) {
		TradePlan plan = plans.findById(planId).orElse(null);
		if (plan == null) {
			return null;
		}
		locks.lock(plan.getUserId());
		return plans.findById(planId).orElseThrow();
	}

	// ================================================================ GTTs

	/**
	 * Settles a GTT: one whose send had no answer is looked for, an active one is read (it may have
	 * fired or ended), a delete not yet confirmed is sent again. Called by the {@link Reconciler}.
	 */
	public void checkGtt(long gttId) {
		if (queue.get() != null) {
			queue.get().add(() -> checkGttNow(gttId));
			return;
		}
		runQueued(() -> checkGttNow(gttId));
	}

	/**
	 * A stop order that a GTT placed has not filled in time (the price gapped past its limit): it is
	 * cancelled and the position closed at market. Called by the {@link Reconciler}.
	 */
	public void gttStopOverdue(long orderId) {
		Runnable task = () -> inTransaction(() -> {
			BrokerOrder order = lockedOrder(orderId);
			if (order == null || order.getStatus() != OrderStatus.OPEN || order.getCancelRequestedAt() != null) {
				return null;
			}
			TradePlan plan = plans.findById(order.getPlanId()).orElseThrow();
			if (plan.getStatus() != PlanStatus.OPEN) {
				return null;
			}
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), "GTT_STOP_UNFILLED", "The stop's GTT fired, but"
					+ " its limit order at " + order.getLimitPrice() + " has not filled in "
					+ gttSettings.stopFillWait().toSeconds() + " s: cancelling it and closing the position at market.");
			if (plan.isExitRequested()) {
				requestCancel(order);
			} else {
				startExit(plan, ExitReason.STOP);
			}
			return null;
		});
		if (queue.get() != null) {
			queue.get().add(task);
			return;
		}
		runQueued(task);
	}

	private GttTrigger newGtt(TradePlan plan, GttTrigger fresh) {
		GttTrigger gtt = gtts.save(fresh);
		journal.plan(plan, "GTT_CREATED", describe(gtt));
		long id = gtt.getId();
		later(() -> sendGtt(id));
		return gtt;
	}

	static String describe(GttTrigger g) {
		if (g.getRole() == GttTrigger.Role.ENTRY) {
			return "Entry GTT: " + g.getSide() + " " + g.getQuantity() + " when the price reaches " + g.getTriggerPrice()
					+ ", limit " + g.getLimitPrice() + ".";
		}
		return "Stop and target as one GTT: " + g.getSide() + " " + g.getQuantity() + " at the stop "
				+ g.getTriggerPrice() + " (limit " + g.getLimitPrice() + ") or the target " + g.getTargetTrigger() + ".";
	}

	private void sendGtt(long gttId) {
		GttTrigger gtt = inTransaction(() -> {
			GttTrigger found = lockedGtt(gttId);
			if (found == null || found.getState() != GttTrigger.State.PENDING_SEND || found.getSentAt() != null) {
				return null;
			}
			if (found.getDeleteRequestedAt() != null) {
				// Deleted before it went out: never send it.
				found.deleted(clock.instant());
				TradePlan plan = plans.findById(found.getPlanId()).orElseThrow();
				journal.plan(plan, "GTT_DELETED", "Deleted before it was sent.");
				afterGttGone(found, plan, true);
				return null;
			}
			found.sending(clock.instant());
			return found;
		});
		if (gtt == null) {
			return;
		}
		GttRequest request = gtt.request();
		SendResult result = callGtt(gtt.getBrokerCode(), broker -> broker.placeGtt(request));
		inTransaction(() -> {
			applyGttSend(gttId, result);
			return null;
		});
	}

	private void applyGttSend(long gttId, SendResult result) {
		GttTrigger gtt = lockedGtt(gttId);
		TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
		Instant now = clock.instant();
		switch (result) {
			case SendResult.Accepted accepted -> {
				if (gtt.getState() == GttTrigger.State.PENDING_SEND || gtt.getState() == GttTrigger.State.UNKNOWN) {
					gtt.active(accepted.brokerOrderId(), now.plus(gttSettings.checkEvery()), now);
					journal.plan(plan, "GTT_ACTIVE", roleName(gtt) + " GTT is at the broker as " + accepted.brokerOrderId()
							+ ".");
					afterGttActive(gtt);
				}
			}
			case SendResult.Rejected rejected -> {
				gtt.failed(rejected.message(), now);
				journal.plan(plan, "GTT_REFUSED", roleName(gtt) + " GTT was refused: " + rejected.message());
				afterGttFailed(gtt, plan);
			}
			case SendResult.Unknown unknown -> {
				gtt.unknown(unknown.detail(), base(gtt).plus(LOOKUPS.getFirst()), now);
				journal.plan(plan, "GTT_UNKNOWN", "No answer from the broker for the " + roleName(gtt).toLowerCase(
						java.util.Locale.ROOT) + " GTT (" + unknown.detail() + "); looking for it, never re-sending.");
			}
		}
	}

	/** A delete asked for while its send was unsettled goes now. */
	private void afterGttActive(GttTrigger gtt) {
		if (gtt.getDeleteRequestedAt() != null) {
			long id = gtt.getId();
			later(() -> sendGttDelete(id));
		}
	}

	/** The GTT was never placed (refused, or it never arrived). */
	private void afterGttFailed(GttTrigger gtt, TradePlan plan) {
		Instant now = clock.instant();
		if (gtt.getRole() == GttTrigger.Role.ENTRY) {
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				return;
			}
			if (gtt.getDeleteRequestedAt() != null) {
				plan.cancel(now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_CANCELLED", "Cancelled before its GTT was placed.");
			} else {
				plan.failed("The entry GTT was not placed: " + gtt.getMessage(), now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_FAILED", "The entry GTT was not placed: " + gtt.getMessage());
			}
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (plan.isExitRequested()) {
			exitIfClear(plan);
			return;
		}
		if (plan.isConvertRequested()) {
			convertIfClear(plan);
			return;
		}
		journal.alert(plan.getUserId(), plan.getId(), null, "GTT_NOT_PLACED", "The stop and target GTT was not placed ("
				+ gtt.getMessage() + "): a stop and a target order for the day protect the position instead.");
		dayProtection(plan);
	}

	private void checkGttNow(long gttId) {
		GttTrigger snapshot = inTransaction(() -> gtts.findById(gttId).orElse(null));
		if (snapshot == null || !snapshot.getState().isLive()) {
			return;
		}
		if (snapshot.getState() == GttTrigger.State.PENDING_SEND && snapshot.getSentAt() == null) {
			sendGtt(gttId); // stored, never sent (stopped before the send)
			return;
		}
		Optional<GttReport> found;
		try {
			GttBroker broker = gttBroker(snapshot.getBrokerCode())
					.orElseThrow(() -> new IllegalStateException("No GTT broker " + snapshot.getBrokerCode()));
			found = snapshot.getState() == GttTrigger.State.ACTIVE
					? broker.findGtt(snapshot.getUserId(), snapshot.getBrokerGttId())
					: broker.findLike(snapshot.request(), base(snapshot));
		} catch (RuntimeException e) {
			log.warn("Check of GTT {} failed: {}", gttId, e.toString());
			inTransaction(() -> {
				GttTrigger gtt = lockedGtt(gttId);
				gtt.checkAgainAt(clock.instant().plus(LOOKUP_RETRY), clock.instant());
				return null;
			});
			return;
		}
		inTransaction(() -> {
			GttTrigger gtt = lockedGtt(gttId);
			if (!gtt.getState().isLive()) {
				return null;
			}
			TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
			Instant now = clock.instant();
			if (gtt.getState() != GttTrigger.State.ACTIVE) {
				// Sent with no answer (or cut short mid-send): it may be at the broker.
				gtt.lookedFor(null, now);
				if (found.isPresent()) {
					gtt.active(found.get().gttId(), now.plus(gttSettings.checkEvery()), now);
					journal.plan(plan, "GTT_FOUND", roleName(gtt) + " GTT found at the broker as " + found.get().gttId()
							+ ".");
					afterGttActive(gtt);
					applyGttReport(gtt, plan, found.get());
					return null;
				}
				if (gtt.getLookups() < LOOKUPS.size()) {
					gtt.checkAgainAt(base(gtt).plus(LOOKUPS.get(gtt.getLookups())), now);
					return null;
				}
				gtt.failed("The broker shows no such GTT: the send never arrived.", now);
				journal.alert(plan.getUserId(), plan.getId(), null, "GTT_NOT_FOUND", roleName(gtt) + " GTT was not found"
						+ " at the broker after " + LOOKUPS.getLast().toSeconds() + " s: taken as never placed. If one"
						+ " shows in the broker's GTT list, delete it there.");
				afterGttFailed(gtt, plan);
				return null;
			}
			if (found.isEmpty()) {
				boolean byUs = gtt.getDeleteRequestedAt() != null;
				if (byUs) {
					gtt.deleted(now);
				} else {
					gtt.ended("missing", "The broker no longer lists it.", now);
				}
				journal.plan(plan, byUs ? "GTT_DELETED" : "GTT_ENDED", roleName(gtt) + " GTT "
						+ (byUs ? "deleted." : "is no longer listed by the broker."));
				afterGttGone(gtt, plan, byUs);
				return null;
			}
			applyGttReport(gtt, plan, found.get());
			return null;
		});
	}

	private void applyGttReport(GttTrigger gtt, TradePlan plan, GttReport report) {
		Instant now = clock.instant();
		switch (report.status()) {
			case ACTIVE -> {
				adoptBrokerPrices(gtt, plan, report);
				if (gtt.getDeleteRequestedAt() != null
						&& !now.isBefore(gtt.getDeleteRequestedAt().plus(GTT_DELETE_CONFIRM))) {
					long id = gtt.getId();
					later(() -> sendGttDelete(id)); // still there after our delete: asking again is safe
				}
				gtt.checkAgainAt(now.plus(gttSettings.checkEvery()), now);
			}
			case TRIGGERED -> fired(gtt, plan, report);
			case ENDED -> {
				boolean byUs = gtt.getDeleteRequestedAt() != null;
				if (byUs) {
					gtt.deleted(now);
				} else {
					gtt.ended(report.brokerStatus(), "Ended at the broker: " + report.brokerStatus() + ".", now);
				}
				journal.plan(plan, byUs ? "GTT_DELETED" : "GTT_ENDED", roleName(gtt) + " GTT "
						+ (byUs ? "deleted." : "ended at the broker (" + report.brokerStatus() + ")."));
				afterGttGone(gtt, plan, byUs);
			}
		}
	}

	/** The GTT fired: the order it placed becomes one of the plan's orders, known by the broker's id. */
	private void fired(GttTrigger gtt, TradePlan plan, GttReport report) {
		Instant now = clock.instant();
		int index = -1;
		for (int i = 0; i < report.legs().size(); i++) {
			if (report.legs().get(i).fired()) {
				index = i;
				break;
			}
		}
		if (index < 0) {
			gtt.checkAgainAt(now.plus(gttSettings.checkEvery()), now); // fired, its order not shown yet
			return;
		}
		GttReport.Leg leg = report.legs().get(index);
		GttTrigger.Leg which = gtt.legAt(index);
		gtt.triggered(which, report.brokerStatus(), now);
		if (leg.orderRefused() || leg.orderId() == null) {
			legRefused(gtt, plan, which, leg.reason());
			return;
		}
		OrderRole role = switch (which) {
			case ENTRY -> OrderRole.ENTRY;
			case STOP -> OrderRole.STOP;
			case TARGET -> OrderRole.TARGET;
		};
		BigDecimal limit = leg.limit() != null ? leg.limit() : gtt.limitOf(which);
		BrokerOrder order = orders.save(BrokerOrder.fromGtt(plan, gtt, role, limit, leg.orderId(), now));
		journal.order(order, "GTT_TRIGGERED", "The GTT fired at " + leg.trigger() + " and placed " + role + " "
				+ order.getSide() + " " + order.getQuantity() + " LIMIT " + limit + " as " + leg.orderId() + ".");
		if (role != OrderRole.ENTRY && plan.getStatus() == PlanStatus.OPEN && plan.isConvertRequested()
				&& !plan.isExitRequested()) {
			// The price reached the stop or target as the GTT was being deleted: its order is kept.
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), "CONVERT_DROPPED", "The GTT fired while the"
					+ " position was being converted: the conversion is dropped and the " + role + " order works.");
			plan.convertEnded(now);
		}
		boolean wanted = role == OrderRole.ENTRY
				? plan.getStatus() == PlanStatus.PENDING_ENTRY && gtt.getDeleteRequestedAt() == null
				: plan.getStatus() == PlanStatus.OPEN && !plan.isExitRequested();
		if (!wanted) {
			requestCancel(order); // cancelled or being closed meanwhile: its order goes too
		}
		long id = order.getId();
		later(() -> refreshGttOrder(id));
	}

	private void legRefused(GttTrigger gtt, TradePlan plan, GttTrigger.Leg which, String reason) {
		Instant now = clock.instant();
		String why = reason == null || reason.isBlank() ? "no reason given" : reason;
		if (which == GttTrigger.Leg.ENTRY) {
			if (plan.getStatus() == PlanStatus.PENDING_ENTRY) {
				plan.failed("The GTT fired but the broker refused its order: " + why, now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_FAILED", "The GTT fired but the broker refused its order: " + why);
			}
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		journal.alert(plan.getUserId(), plan.getId(), null, "GTT_ORDER_REFUSED", "The GTT's "
				+ which.name().toLowerCase(java.util.Locale.ROOT) + " fired but the broker refused its order (" + why
				+ "): closing the position at market.");
		if (plan.isExitRequested()) {
			exitIfClear(plan);
		} else {
			startExit(plan, ExitReason.NO_STOP);
		}
	}

	/** The order a GTT just placed, read at once (its fill may already be past). */
	private void refreshGttOrder(long orderId) {
		BrokerOrder snapshot = inTransaction(() -> orders.findById(orderId).orElse(null));
		if (snapshot == null || snapshot.getStatus() != OrderStatus.OPEN) {
			return;
		}
		Optional<BrokerOrderReport> found;
		try {
			BrokerAdapter adapter = brokers.find(snapshot.getBrokerCode())
					.orElseThrow(() -> new IllegalStateException("No adapter for " + snapshot.getBrokerCode()));
			found = adapter.findByBrokerOrderId(snapshot.getUserId(), snapshot.getBrokerOrderId());
		} catch (RuntimeException e) {
			log.warn("Reading order {} placed by a GTT failed: {}; the order stream brings its news",
					snapshot.getBrokerOrderId(), e.toString());
			return;
		}
		found.ifPresent(report -> inTransaction(() -> {
			applyUpdate(snapshot.getBrokerCode(), snapshot.getUserId(), report);
			return null;
		}));
	}

	/** The GTT is gone without placing an order: deleted by us, or ended at the broker. */
	private void afterGttGone(GttTrigger gtt, TradePlan plan, boolean byUs) {
		Instant now = clock.instant();
		if (gtt.getRole() == GttTrigger.Role.ENTRY) {
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				return;
			}
			if (byUs) {
				plan.cancel(now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_CANCELLED", "Cancelled: its GTT was deleted.");
			} else {
				plan.failed("The entry GTT ended at the broker (" + gtt.getBrokerStatus() + ").", now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, "PLAN_FAILED", "The entry GTT ended at the broker (" + gtt.getBrokerStatus() + ").");
			}
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return;
		}
		if (plan.isExitRequested()) {
			exitIfClear(plan);
			return;
		}
		if (plan.isConvertRequested()) {
			convertIfClear(plan);
			return;
		}
		if (byUs) {
			return;
		}
		long ended = gtts.findByPlanIdOrderById(plan.getId()).stream()
				.filter(g -> g.getRole() == GttTrigger.Role.PROTECT
						&& (g.getState() == GttTrigger.State.ENDED || g.getState() == GttTrigger.State.FAILED))
				.count();
		if (ended > 1) {
			journal.alert(plan.getUserId(), plan.getId(), null, "GTT_ENDED", "The stop and target GTT ended at the broker"
					+ " again (" + gtt.getBrokerStatus() + "): a stop and a target order for the day protect the position"
					+ " instead.");
			dayProtection(plan);
		} else {
			journal.alert(plan.getUserId(), plan.getId(), null, "GTT_ENDED", "The stop and target GTT ended at the broker ("
					+ gtt.getBrokerStatus() + "): it is placed again.");
			protect(plan, plan.getEntryFillPrice());
		}
	}

	/**
	 * The broker's GTT shows other prices than ours (a change whose answer was lost, or one made on
	 * the broker's site): what the broker holds is what will happen, so the plan follows it.
	 */
	private void adoptBrokerPrices(GttTrigger gtt, TradePlan plan, GttReport report) {
		List<GttReport.Leg> legs = report.legs();
		boolean entry = gtt.getRole() == GttTrigger.Role.ENTRY;
		if (legs.size() != (entry ? 1 : 2)) {
			return;
		}
		int stopAt = entry || gtt.legAt(0) == GttTrigger.Leg.STOP ? 0 : 1;
		BigDecimal trigger = legs.get(stopAt).trigger();
		BigDecimal limit = legs.get(stopAt).limit();
		BigDecimal targetTrigger = entry ? null : legs.get(1 - stopAt).trigger();
		BigDecimal targetLimit = entry ? null : legs.get(1 - stopAt).limit();
		if (trigger == null || limit == null || (!entry && (targetTrigger == null || targetLimit == null))) {
			return;
		}
		if (same(trigger, gtt.getTriggerPrice()) && same(limit, gtt.getLimitPrice())
				&& same(targetTrigger, gtt.getTargetTrigger()) && same(targetLimit, gtt.getTargetLimit())) {
			return;
		}
		Instant now = clock.instant();
		gtt.repriced(trigger, limit, targetTrigger, targetLimit, gtt.getLastPrice(), now);
		journal.alert(plan.getUserId(), plan.getId(), null, "GTT_PRICES_DIFFER", "The broker's GTT shows other prices"
				+ " than AlgoTrade had (a change with no answer, or one made on the broker's site): the plan now follows"
				+ " the broker.");
		if (entry && plan.getStatus() == PlanStatus.PENDING_ENTRY) {
			changePlan(plan, trigger, null, null, now);
		} else if (!entry && plan.getStatus() == PlanStatus.OPEN) {
			changePlan(plan, null, trigger, targetTrigger, now);
		}
	}

	private static boolean same(BigDecimal a, BigDecimal b) {
		return a == null ? b == null : b != null && a.compareTo(b) == 0;
	}

	private void requestGttDelete(GttTrigger gtt) {
		if (gtt.getDeleteRequestedAt() != null) {
			return;
		}
		gtt.deleteRequested(clock.instant());
		TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
		journal.plan(plan, "GTT_DELETE_REQUESTED", roleName(gtt) + " GTT: delete asked for.");
		if (gtt.getState() == GttTrigger.State.ACTIVE) {
			long id = gtt.getId();
			later(() -> sendGttDelete(id));
		}
		// Not sent yet: it never goes. Sent with no answer: deleted once found.
	}

	private void sendGttDelete(long gttId) {
		GttTrigger gtt = inTransaction(() -> {
			GttTrigger found = lockedGtt(gttId);
			return found != null && found.getState() == GttTrigger.State.ACTIVE && found.getBrokerGttId() != null
					? found : null;
		});
		if (gtt == null) {
			return;
		}
		SendResult result = callGtt(gtt.getBrokerCode(), broker -> broker.deleteGtt(gtt.getUserId(),
				gtt.getBrokerGttId()));
		switch (result) {
			case SendResult.Accepted _ -> inTransaction(() -> {
				GttTrigger found = lockedGtt(gttId);
				if (found.getState() == GttTrigger.State.ACTIVE) {
					found.deleted(clock.instant());
					TradePlan plan = plans.findById(found.getPlanId()).orElseThrow();
					journal.plan(plan, "GTT_DELETED", roleName(found) + " GTT deleted.");
					afterGttGone(found, plan, true);
				}
				return null;
			});
			case SendResult.Rejected _ -> checkGttNow(gttId); // usually: it fired a moment ago
			case SendResult.Unknown _ -> {
				// The next check reads it and asks again if it is still there.
			}
		}
	}

	private boolean hasGttProtection(TradePlan plan) {
		return liveGtts(plan).stream().anyMatch(g -> g.getRole() == GttTrigger.Role.PROTECT);
	}

	/** The plan's live GTT of {@code role}, if it can be changed now. */
	private GttTrigger changeableGtt(TradePlan plan, GttTrigger.Role role) {
		GttTrigger gtt = liveGtts(plan).stream().filter(g -> g.getRole() == role).findFirst().orElse(null);
		if (gtt == null || gtt.getState() != GttTrigger.State.ACTIVE || gtt.getBrokerGttId() == null) {
			throw TradingException.conflict("GTT_NOT_SETTLED", "The GTT is not active at the broker yet; try again in a"
					+ " moment.");
		}
		if (gtt.getDeleteRequestedAt() != null) {
			throw TradingException.conflict("GTT_DELETING", "The GTT is being deleted.");
		}
		return gtt;
	}

	private void startGttChange(TradePlan plan, GttTrigger gtt, BigDecimal entry, BigDecimal stop, BigDecimal target,
			BigDecimal lastPrice) {
		journal.plan(plan, "CHANGE_REQUESTED", roleName(gtt) + " GTT to "
				+ (entry != null ? "entry " + entry : "")
				+ (stop != null ? (entry != null ? ", " : "") + "stop " + stop : "")
				+ (target != null ? (entry != null || stop != null ? ", " : "") + "target " + target : "") + ".");
		long id = gtt.getId();
		String key = gttKey(gtt);
		later(() -> {
			if (!gttChanging.add(key)) {
				return;
			}
			try {
				sendGttChange(id, entry, stop, target, lastPrice);
			} finally {
				gttChanging.remove(key);
			}
		});
	}

	private void sendGttChange(long gttId, BigDecimal entry, BigDecimal stop, BigDecimal target, BigDecimal lastPrice) {
		record Sending(String brokerCode, String brokerGttId, GttRequest request, BigDecimal trigger, BigDecimal limit,
				BigDecimal targetTrigger, BigDecimal targetLimit, BigDecimal lastPrice) {}
		Sending sending = inTransaction(() -> {
			GttTrigger gtt = lockedGtt(gttId);
			TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
			if (gtt.getState() != GttTrigger.State.ACTIVE || gtt.getDeleteRequestedAt() != null) {
				journal.plan(plan, "CHANGE_FAILED", "The GTT is " + gtt.getState() + " now: the plan keeps its prices.");
				return null;
			}
			BigDecimal last = lastPrice != null ? lastPrice : gtt.getLastPrice();
			if (gtt.getRole() == GttTrigger.Role.ENTRY) {
				return new Sending(gtt.getBrokerCode(), gtt.getBrokerGttId(), gtt.requestWith(entry, entry, null, null,
						last), entry, entry, null, null, last);
			}
			BigDecimal trigger = stop != null ? stop : gtt.getTriggerPrice();
			BigDecimal limit = stop != null
					? GttTrigger.stopLimit(stop, gtt.getSide(), gttSettings.stopLimitPercent(), plan.getTickSize())
					: gtt.getLimitPrice();
			BigDecimal targetTrigger = target != null ? target : gtt.getTargetTrigger();
			BigDecimal targetLimit = target != null ? target : gtt.getTargetLimit();
			return new Sending(gtt.getBrokerCode(), gtt.getBrokerGttId(), gtt.requestWith(trigger, limit, targetTrigger,
					targetLimit, last), trigger, limit, targetTrigger, targetLimit, last);
		});
		if (sending == null) {
			return;
		}
		SendResult result = callGtt(sending.brokerCode(), broker -> broker.modifyGtt(sending.brokerGttId(),
				sending.request()));
		inTransaction(() -> {
			GttTrigger gtt = lockedGtt(gttId);
			TradePlan plan = plans.findById(gtt.getPlanId()).orElseThrow();
			Instant now = clock.instant();
			switch (result) {
				case SendResult.Accepted _ -> {
					gtt.repriced(sending.trigger(), sending.limit(), sending.targetTrigger(), sending.targetLimit(),
							sending.lastPrice(), now);
					journal.plan(plan, "GTT_CHANGED", describe(gtt));
					boolean entryGtt = gtt.getRole() == GttTrigger.Role.ENTRY;
					if (entryGtt && plan.getStatus() == PlanStatus.PENDING_ENTRY) {
						changePlan(plan, entry, stop, target, now);
					} else if (!entryGtt && plan.getStatus() == PlanStatus.OPEN) {
						changePlan(plan, null, stop, target, now);
					}
				}
				case SendResult.Rejected rejected -> journal.plan(plan, "CHANGE_FAILED", "The broker refused the GTT"
						+ " change: " + rejected.message() + " The plan keeps its prices.");
				case SendResult.Unknown unknown -> {
					journal.plan(plan, "CHANGE_UNKNOWN", "No answer from the broker to the GTT change ("
							+ unknown.detail() + "); the GTT is read from the broker to see which prices it has.");
					gtt.checkAgainAt(now, now);
				}
			}
			return null;
		});
	}

	/** Calls the broker's GTTs; none refuses, one that throws is UNKNOWN (never retried). */
	private SendResult callGtt(String brokerCode, Function<GttBroker, SendResult> send) {
		Optional<GttBroker> broker = gttBroker(brokerCode);
		if (broker.isEmpty()) {
			return new SendResult.Rejected(ErrorCategory.BROKER_DOWN, brokerCode + " has no GTTs here.");
		}
		try {
			return send.apply(broker.get());
		} catch (RuntimeException e) {
			log.error("{} GTT call failed; treating the outcome as unknown", brokerCode, e);
			return new SendResult.Unknown(e.getClass().getSimpleName() + ": " + e.getMessage());
		}
	}

	private Optional<GttBroker> gttBroker(String brokerCode) {
		return brokers.find(brokerCode).filter(GttBroker.class::isInstance).map(GttBroker.class::cast);
	}

	private List<GttTrigger> liveGtts(TradePlan plan) {
		return gtts.findByPlanIdAndStateIn(plan.getId(), LIVE_GTT);
	}

	/** The GTT, after taking its user's lock (null if it does not exist). */
	private GttTrigger lockedGtt(long gttId) {
		Long userId = gtts.userIdOf(gttId).orElse(null);
		if (userId == null) {
			return null;
		}
		locks.lock(userId);
		return gtts.findById(gttId).orElseThrow();
	}

	private static Instant base(GttTrigger gtt) {
		return gtt.getSentAt() != null ? gtt.getSentAt() : gtt.getCreatedAt();
	}

	private static String roleName(GttTrigger gtt) {
		return gtt.getRole() == GttTrigger.Role.ENTRY ? "Entry" : "Stop and target";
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
		locks.lock(userId);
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

	/** Ids are counted per side: paper's GTT 5 and live's GTT 5 are different GTTs. */
	private static String gttKey(GttTrigger gtt) {
		return TradingMode.of(gtt.getBrokerCode()).name() + ":" + gtt.getId();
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
