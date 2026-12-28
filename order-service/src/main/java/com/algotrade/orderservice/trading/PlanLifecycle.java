package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.charges.ChargeAdjustment;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.charges.HoldingCost;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;

/**
 * A plan from its decision to its close: it is stored, its money set aside and its entry sent; each
 * order's new state then moves the plan (open and protected, closed, cancelled or failed) and pays the
 * fill's charges. Money AlgoTrade keeps itself (paper) moves by {@link PlanMoney} events.
 */
final class PlanLifecycle extends OrderPart {

	private static final Logger log = LoggerFactory.getLogger(PlanLifecycle.class);

	PlanLifecycle(OrderTools tools) {
		super(tools);
	}

	long submit(long userId, PlanRequest request, String clientKey, PlanFacts facts,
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
			decided.keep(facts);
			TradePlan plan = plans.save(decided);
			if (!decision.approved()) {
				journal.plan(plan, JournalEvent.PLAN_REJECTED,
						decision.failures().stream().map(Check::code).collect(Collectors.joining(", ")));
				return plan.getId();
			}
			journal.plan(plan, JournalEvent.PLAN_ACCEPTED, plan.getSide() + " " + plan.getQuantity() + " " + plan.getInstrument()
					+ ", risk " + plan.getRiskAmount() + ".");
			events.publishEvent(new PlanMoney.Blocked(plan, plan.getBlockedAmount(), now));
			if (plan.isGttEntry()) {
				if (facts.judgedPrice() == null) {
					throw new IllegalStateException("A GTT entry needs the last price it was decided at");
				}
				protection.newGtt(plan, GttTrigger.entry(plan, facts.judgedPrice(), now));
				return plan.getId();
			}
			dispatcher.newOrder(plan, OrderRole.ENTRY, plan.entrySide(), OrderType.of(plan.getEntryType()), plan.getEntryPrice(),
					plan.getEntryTrigger(), plan.entryOptions());
			return plan.getId();
		}));
	}

	void exit(long userId, long planId) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			startExit(find(userId, planId), ExitReason.MANUAL);
			return null;
		});
	}

	boolean squareOff(long userId, long planId) {
		return drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.isLeg()) {
				return strategy.closeWhole(plan, ExitReason.SQUARE_OFF, "Closed before the broker squares the intraday"
						+ " positions off.");
			}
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
				journal.plan(plan, JournalEvent.CANCEL_REQUESTED, "Intraday entry cancelled: its time is up before the square-off.");
				entries.forEach(dispatcher::requestCancel);
				return true;
			}
			return false;
		});
	}

	void cancel(long userId, long planId) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
				throw new TradingException(TradingError.NOT_PENDING,
						"Only a plan waiting for its entry can be cancelled; this one is " + plan.getStatus() + ".");
			}
			if (plan.isLeg()) {
				strategy.closeWhole(plan, ExitReason.MANUAL, "Cancelled before every leg had filled.");
				return null;
			}
			journal.plan(plan, JournalEvent.CANCEL_REQUESTED, "Cancel asked for.");
			live(plan, EnumSet.of(OrderRole.ENTRY)).forEach(dispatcher::requestCancel);
			liveGtts(plan).forEach(protection::requestGttDelete);
			return null;
		});
	}

	int cancelWaitingEntries(long userId, String brokerCode, String why) {
		ModeContext.require();
		return work.driveTogether(() -> {
			locks.lock(userId);
			List<TradePlan> waiting = plans.findByUserIdAndStatus(userId, PlanStatus.PENDING_ENTRY).stream()
					.filter(p -> brokerCode == null || brokerCode.equals(p.getBrokerCode())).toList();
			for (TradePlan plan : waiting) {
				if (plan.isLeg()) {
					strategy.closeWhole(plan, ExitReason.UNWOUND, "Stopped before every leg had filled: " + why);
					continue;
				}
				journal.plan(plan, JournalEvent.KILL_SWITCH, "Waiting entry cancelled: " + why);
				live(plan, EnumSet.of(OrderRole.ENTRY)).forEach(dispatcher::requestCancel);
				liveGtts(plan).forEach(protection::requestGttDelete);
			}
			return waiting.size();
		});
	}

	List<Long> traders() {
		return locks.traders();
	}

	// ---------------------------------------------------------------- expiry

	/**
	 * The exchange settled the plan's expired contract at {@code price}: an open position closes at
	 * what one unit is worth (an option's intrinsic value, a future's price), with no order; its money
	 * is released, the settlement charged, and whatever is still working at the broker cancelled. The
	 * contract is the plan's snapshot.
	 *
	 * @param delivered null: as the snapshot says
	 * @param manual    the price was typed by the trader
	 * @return false when the plan is no longer open (nothing done)
	 */
	boolean settle(long userId, long planId, SettlementPrice price, Boolean delivered, boolean manual) {
		if (!manual && !price.verified()) {
			throw new IllegalArgumentException("An automatic settlement takes only a verified price");
		}
		return drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.getStatus() != PlanStatus.OPEN) {
				if (manual) {
					throw new TradingException(TradingError.NOT_OPEN, "Only an open position is settled; plan " + planId
							+ " is " + plan.getStatus() + ".");
				}
				return false;
			}
			InstrumentSnapshot snapshot = plan.snapshot().orElseThrow(() -> new TradingException(TradingError.CONTRACT_INVALID,
					plan.getInstrument() + " has no contract snapshot: it is not a future or option AlgoTrade can settle."));
			Instant now = clock.instant();
			if (!expiries.stopped(plan, now)) {
				throw new TradingException(TradingError.CONTRACT_NOT_EXPIRED, plan.getInstrument() + " trades until "
						+ expiries.stopsTrading(plan).orElseThrow() + ": close it with an exit instead.");
			}
			SettlementType type = settlementType(plan, snapshot, delivered);
			if (plan.isConvertRequested()) {
				journal.plan(plan, JournalEvent.CONVERT_DROPPED, "The conversion to " + plan.getConvertTo()
						+ " is dropped: the contract expired.");
			}
			BigDecimal value = snapshot.valueAt(price.price()).setScale(2, java.math.RoundingMode.HALF_UP); // as prices are kept
			BigDecimal pnl = plan.settle(value, now);
			release(plan, pnl);
			ChargesService.Settled charged = charges.settle(plan, snapshot, price, type, value, pnl, manual);
			plan.addCharges(charged.total(), now);
			pay(plan, charged.total(), now);
			String at = (manual ? "settlement price typed: " : price.spot() + " closed at ") + price.price()
					+ (price.verified() ? ", verified" : "");
			journal.plan(plan, JournalEvent.EXPIRY_SETTLED, charged.outcome() + " at expiry (" + at + "): " + charged.note(),
					charged.total());
			journal.plan(plan, JournalEvent.POSITION_CLOSED, ExitReason.EXPIRED + " at " + value + ", profit " + pnl + ".",
					value);
			if (charged.outcome() == com.algotrade.orderservice.charges.ExpirySettlement.Outcome.DELIVERED) {
				journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.EXPIRY_DELIVERED, plan.getInstrument()
						+ " settles by delivery: " + plan.getQuantity() + " x " + plan.units().stripTrailingZeros().toPlainString()
						+ " shares of " + snapshot.underlying() + " are delivered to or from the demat at the broker. They are"
						+ " listed under deliveries; AlgoTrade manages no position in them.");
			}
			live(plan, EnumSet.allOf(OrderRole.class)).forEach(dispatcher::requestCancel);
			liveGtts(plan).forEach(protection::requestGttDelete);
			strategy.legMoved(plan);
			return true;
		});
	}

	/**
	 * How the contract settles: as its snapshot says; the trader's {@code delivered} only where the snapshot
	 * has no rule (an MCX contract), and never against one (400 CONTRACT_INVALID).
	 */
	private static SettlementType settlementType(TradePlan plan, InstrumentSnapshot snapshot, Boolean delivered) {
		SettlementType kept = snapshot.settlement();
		if (kept == null) {
			return delivered == null ? null : delivered ? SettlementType.PHYSICAL : SettlementType.CASH;
		}
		if (delivered != null && delivered != (kept == SettlementType.PHYSICAL)) {
			throw new TradingException(TradingError.CONTRACT_INVALID, plan.getInstrument() + " settles "
					+ (kept == SettlementType.PHYSICAL ? "by delivery" : "in cash") + ", as its broker's list said when the"
					+ " plan was made, not " + (delivered ? "by delivery" : "in cash") + ".");
		}
		return kept;
	}

	/**
	 * A plan whose entry still waits when its contract stops trading: the entry is cancelled (when the
	 * broker has nothing left of it, the plan is cancelled at once).
	 *
	 * @return whether anything was done
	 */
	boolean expireWaiting(long userId, long planId) {
		return drive(() -> {
			locks.lock(userId);
			requireReady();
			TradePlan plan = find(userId, planId);
			if (plan.getStatus() != PlanStatus.PENDING_ENTRY || !expiries.stopped(plan, clock.instant())) {
				return false;
			}
			List<BrokerOrder> live = live(plan, EnumSet.of(OrderRole.ENTRY));
			List<GttTrigger> gttsLeft = liveGtts(plan);
			if (live.isEmpty() && gttsLeft.isEmpty()) {
				plan.cancel(clock.instant());
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_CANCELLED, "The contract expired before the entry filled.");
				strategy.legMoved(plan);
				return true;
			}
			List<BrokerOrder> entries = live.stream().filter(o -> o.getCancelRequestedAt() == null).toList();
			List<GttTrigger> waiting = gttsLeft.stream().filter(g -> g.getDeleteRequestedAt() == null).toList();
			if (entries.isEmpty() && waiting.isEmpty()) {
				return false; // its cancels are on their way
			}
			journal.plan(plan, JournalEvent.CANCEL_REQUESTED, "The contract expired before the entry filled: the entry is"
					+ " cancelled.");
			entries.forEach(dispatcher::requestCancel);
			waiting.forEach(protection::requestGttDelete);
			return true;
		});
	}

	/** The plan takes new prices; paper gives back money no longer set aside. */
	void changePlan(TradePlan plan, PlanPrices asked, Instant now) {
		BigDecimal freed = plan.changePrices(asked, now);
		if (freed.signum() > 0) {
			events.publishEvent(new PlanMoney.Released(plan, freed, BigDecimal.ZERO, now));
		}
		journal.plan(plan, JournalEvent.PLAN_CHANGED, (plan.getStatus() == PlanStatus.PENDING_ENTRY ? describeEntry(plan) : "")
				+ "stop " + plan.getStopPrice() + ", target " + plan.getTargetPrice() + ", risk " + plan.getRiskAmount() + ".");
	}

	/** "Entry 101, trigger 100, ": a waiting entry's own prices, empty for a market entry. */
	private static String describeEntry(TradePlan plan) {
		return (plan.getEntryPrice() == null ? "" : "entry " + plan.getEntryPrice() + ", ")
				+ (plan.getEntryTrigger() == null ? "" : "trigger " + plan.getEntryTrigger() + ", ");
	}

	/** Moves the order if allowed, then what that means for its plan. */
	void apply(BrokerOrder order, OrderStatus next, BigDecimal price, String brokerStatus, String message) {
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
			journal.alert(order.getUserId(), order.getPlanId(), order.getId(), JournalEvent.UPDATE_REFUSED, detail);
			return;
		}
		journal.order(order, JournalEvent.orderMovedTo(next), describe(order, message));
		if (next == OrderStatus.OPEN) {
			dispatcher.afterOpen(order);
			opened(order);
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

	/** The order is at the broker: a stop there protects its position in time. */
	void opened(BrokerOrder order) {
		if (order.getRole() == OrderRole.STOP) {
			stopPlaced(plans.findById(order.getPlanId()).orElseThrow());
		}
	}

	/** The position's stop (an order, or a GTT) is at the broker. */
	void stopPlaced(TradePlan plan) {
		if (plan.getStopDueAt() != null) {
			plan.stopPlaced(clock.instant());
		}
	}

	/** The stop of a position just opened did not reach the broker in the time the trader's rules give it. */
	void stopOverdue(long planId) {
		drive(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan == null || plan.getStatus() != PlanStatus.OPEN || plan.isExitRequested() || plan.getStopDueAt() == null
					|| clock.instant().isBefore(plan.getStopDueAt())) {
				return null;
			}
			journal.alert(plan.getUserId(), plan.getId(), null, JournalEvent.STOP_LATE, "The stop was not at the broker within "
					+ plan.getStopWithinSeconds() + " s of the entry, as your rules ask: closing the position at market.");
			startExit(plan, ExitReason.NO_STOP);
			return null;
		});
	}

	/** Charges what holding the plan's shares has cost by now and was not charged yet (MTF). */
	void chargeHolding(long planId) {
		drive(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan != null) {
				chargeHolding(plan);
			}
			return null;
		});
	}

	private void chargeHolding(TradePlan plan) {
		Instant now = clock.instant();
		for (HoldingCost cost : charges.recordHolding(plan)) {
			plan.addCharges(cost.getTotal(), now);
			pay(plan, cost.getTotal(), now);
			journal.plan(plan, JournalEvent.HOLDING_COST, cost.describe(), cost.getTotal());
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
		journal.plan(plan, JournalEvent.CHARGES, total == null
				? "Charges not recorded for the " + order.getRole() + " fill (see its fill charges)."
				: "Charges " + total + " on the " + order.getRole() + " fill: brokerage, taxes and fees.", total);
		for (ChargeAdjustment a : recorded.adjustments()) {
			TradePlan of = a.getPlanId() == plan.getId() ? plan : plans.findById(a.getPlanId()).orElseThrow();
			of.addCharges(a.getTotal(), now);
			pay(of, a.getTotal(), now);
			journal.plan(of, JournalEvent.CHARGES_ADJUSTED, (a.getTotal() == null
					? "Charges correction not recorded: "
					: "Charges " + (a.getTotal().signum() > 0 ? "+" : "") + a.getTotal() + " on the fill of order "
							+ a.getOrderId() + ": ") + a.getNote(), a.getTotal());
		}
	}

	/** On paper, charges come off the cash (a negative amount, given back, goes on it). */
	private void pay(TradePlan plan, BigDecimal amount, Instant now) {
		if (amount != null && amount.signum() != 0) {
			events.publishEvent(new PlanMoney.Charged(plan, amount, now));
		}
	}

	/** The waiting entry of a leg whose strategy closes: cancelled at the broker, or dropped when it was never sent. */
	void dropEntry(TradePlan leg, String why) {
		List<BrokerOrder> entries = live(leg, EnumSet.of(OrderRole.ENTRY));
		if (!entries.isEmpty()) {
			entries.forEach(dispatcher::requestCancel);
			return;
		}
		leg.cancel(clock.instant());
		release(leg, BigDecimal.ZERO);
		journal.plan(leg, JournalEvent.PLAN_CANCELLED, "Its entry was not sent: " + why);
	}

	void onEntry(TradePlan plan, BrokerOrder entry) {
		Instant now = clock.instant();
		if (plan.getStatus() != PlanStatus.PENDING_ENTRY) {
			if (entry.getStatus() == OrderStatus.FILLED) {
				journal.alert(plan.getUserId(), plan.getId(), entry.getId(), JournalEvent.ENTRY_FILLED_LATE, "The entry filled but"
						+ " the plan is already " + plan.getStatus() + ": a position may exist at the broker.");
			}
			return;
		}
		switch (entry.getStatus()) {
			case FILLED -> {
				plan.entryFilled(entry.getFillPrice(), now);
				journal.plan(plan, JournalEvent.POSITION_OPENED, "Open at " + entry.getFillPrice() + ".", entry.getFillPrice());
				protect(plan, entry.getFillPrice());
			}
			case CANCELLED -> {
				plan.cancel(now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_CANCELLED, "Cancelled before the entry filled.");
			}
			case REJECTED -> {
				plan.failed(entry.getStatusMessage(), now);
				release(plan, BigDecimal.ZERO);
				journal.plan(plan, JournalEvent.PLAN_FAILED, "The entry did not reach the market: " + entry.getStatusMessage());
			}
			default -> {
				// not reached: OPEN is handled before
			}
		}
		strategy.legMoved(plan);
	}

	private void onExitSide(TradePlan plan, BrokerOrder order) {
		Instant now = clock.instant();
		if (order.getStatus() == OrderStatus.FILLED) {
			if (plan.getStatus() != PlanStatus.OPEN) {
				journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.EXTRA_FILL, order.getRole()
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
				journal.plan(plan, JournalEvent.CONVERT_DROPPED, "The conversion to " + plan.getConvertTo() + " is dropped: the "
						+ order.getRole() + " filled.");
				plan.convertEnded(now);
			}
			BigDecimal pnl = plan.close(order.getFillPrice(), why, now);
			release(plan, pnl);
			chargeHolding(plan);
			journal.plan(plan, JournalEvent.POSITION_CLOSED, why + " at " + order.getFillPrice() + ", profit " + pnl + ".",
					order.getFillPrice());
			live(plan, EnumSet.allOf(OrderRole.class)).forEach(dispatcher::requestCancel);
			liveGtts(plan).forEach(protection::requestGttDelete);
			strategy.legMoved(plan);
			return;
		}
		if (plan.getStatus() != PlanStatus.OPEN) {
			return; // the other leg of a closed position, gone as asked
		}
		if (order.getStatus() == OrderStatus.REJECTED) {
			switch (order.getRole()) {
				case STOP -> {
					journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.STOP_REJECTED, "The stop was refused ("
							+ order.getStatusMessage() + "): closing the position at market.");
					startExit(plan, ExitReason.NO_STOP);
				}
				case TARGET -> {
					if (order.getGttId() != null && !isProtected(plan)) {
						// The GTT's target leg fired, so its stop leg is gone too.
						journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.TARGET_REJECTED, "The order the GTT"
								+ " placed at the target was refused (" + order.getStatusMessage() + "): closing at market.");
						startExit(plan, ExitReason.NO_STOP);
					} else {
						journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.TARGET_REJECTED, "The target was"
								+ " refused (" + order.getStatusMessage() + "); the stop still protects the position.");
					}
				}
				case EXIT -> {
					String why = "The exit was refused (" + order.getStatusMessage() + ")";
					if (order.getType() == OrderType.MARKET) {
						exitAtLimit(plan, order, why); // the exchange may take no market order for this instrument
					} else {
						reprotect(plan, order, why);
					}
				}
				default -> {
				}
			}
			return;
		}
		// CANCELLED
		if (plan.isExitRequested()) {
			if (order.getRole() == OrderRole.EXIT && order.getCancelRequestedAt() != null) {
				exitAtLimit(plan, order, "The exit did not fill"); // ours: see exitOverdue
			} else if (order.getRole() == OrderRole.EXIT) {
				reprotect(plan, order, "The exit was cancelled by the broker");
			} else {
				exitIfClear(plan);
			}
		} else if (plan.isConvertRequested() && PROTECTIVE.contains(order.getRole())) {
			conversion.convertIfClear(plan); // taken off for the conversion
		} else if (order.getRole() == OrderRole.STOP) {
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.STOP_CANCELLED,
					"The broker cancelled the stop: closing the position at market.");
			startExit(plan, ExitReason.NO_STOP);
		} else if (order.getRole() == OrderRole.TARGET && order.getGttId() != null && !isProtected(plan)) {
			// The GTT's target leg fired and its order was cancelled unfilled (the day ended): protect again.
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), JournalEvent.TARGET_CANCELLED, "The broker cancelled the"
					+ " order the GTT placed at the target; the stop and target are placed again.");
			protect(plan, order.getLimitPrice());
		}
	}

	void startExit(TradePlan plan, ExitReason why) {
		if (plan.isConvertRequested() && !plan.isConvertSent()) {
			journal.plan(plan, JournalEvent.CONVERT_DROPPED, "The conversion to " + plan.getConvertTo() + " is dropped: the"
					+ " position is being closed.");
			plan.convertEnded(clock.instant());
		}
		plan.requestExit(why, clock.instant());
		journal.plan(plan, JournalEvent.EXIT_REQUESTED, switch (why) {
			case MANUAL -> "Closing at market.";
			case SQUARE_OFF -> "Closing at market before the broker squares the intraday position off.";
			default -> "Closing at market: " + why + ".";
		});
		live(plan, PROTECTIVE).forEach(dispatcher::requestCancel);
		liveGtts(plan).forEach(protection::requestGttDelete);
		exitIfClear(plan);
	}

	/** Sends the exit once no stop or target can still fill (so the position is never closed twice). */
	void exitIfClear(TradePlan plan) {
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
			dispatcher.newOrder(plan, OrderRole.EXIT, plan.entrySide().opposite(), OrderType.MARKET, null, null, plan.closingOptions());
		}
	}

	/** An exit asked for before a restart whose order was not sent yet goes on (on start-up). */
	void resumeExit(long planId) {
		drive(() -> {
			TradePlan plan = lockedPlan(planId);
			if (plan != null && plan.getStatus() == PlanStatus.OPEN && plan.isExitRequested()) {
				exitIfClear(plan);
			}
			return null;
		});
	}

	/**
	 * A stop whose trigger was reached, or an exit, has not filled in time (the price moved past its limit): it
	 * is cancelled and the position closed at the price of now.
	 */
	void overdue(long orderId) {
		drive(() -> {
			BrokerOrder order = lockedOrder(orderId);
			if (order == null || order.getStatus() != OrderStatus.OPEN || order.getCancelRequestedAt() != null) {
				return null;
			}
			TradePlan plan = plans.findById(order.getPlanId()).orElseThrow();
			if (plan.getStatus() != PlanStatus.OPEN) {
				return null;
			}
			boolean stop = order.getRole() == OrderRole.STOP;
			journal.alert(plan.getUserId(), plan.getId(), order.getId(), stop ? JournalEvent.STOP_UNFILLED
					: JournalEvent.EXIT_UNFILLED, (stop ? "The stop was reached, but its order" : "The exit order")
							+ (order.getLimitPrice() == null ? "" : " at " + order.getLimitPrice()) + " has not filled in "
							+ protectionSettings.fillWait().toSeconds() + " s: cancelling it and closing the position at the"
							+ " price of now.");
			if (plan.isExitRequested()) {
				dispatcher.requestCancel(order);
			} else {
				startExit(plan, ExitReason.STOP);
			}
			return null;
		});
	}

	/**
	 * Closes the position with a limit order a little beyond the last price, where a market order was refused
	 * (stock options, for one) or did not fill. The price is read from the broker first, outside any
	 * transaction; without one the position's stop and target go back.
	 */
	private void exitAtLimit(TradePlan plan, BrokerOrder failed, String why) {
		long planId = plan.getId();
		long failedId = failed.getId();
		later(() -> {
			BigDecimal last = lastPrice(planId);
			inTransaction(() -> {
				TradePlan current = lockedPlan(planId);
				if (current.getStatus() != PlanStatus.OPEN || !current.isExitRequested()) {
					return null;
				}
				if (last == null) {
					reprotect(current, orders.findById(failedId).orElseThrow(), why);
					return null;
				}
				BigDecimal limit = beyond(current, last);
				journal.plan(current, JournalEvent.EXIT_AT_LIMIT, why + ": closing with a limit order at " + limit + ", the last"
						+ " price being " + last + ".");
				dispatcher.newOrder(current, OrderRole.EXIT, current.entrySide().opposite(), OrderType.LIMIT, limit, null,
						current.closingOptions());
				return null;
			});
		});
	}

	/** The broker's last price of the plan's instrument; null when it cannot be read. */
	private BigDecimal lastPrice(long planId) {
		TradePlan plan = inTransaction(() -> plans.findById(planId).orElseThrow());
		try {
			return brokers.find(plan.getBrokerCode()).flatMap(b -> b.prices().quote(plan.getUserId(), plan.getInstrument()))
					.map(Quote::lastPrice).orElse(null);
		} catch (RuntimeException e) {
			log.warn("No last price of {} for the exit of plan {}: {}", plan.getInstrument(), planId, e.toString());
			return null;
		}
	}

	/** The exit failed: the position is still open, so its stop and target go back (a leg's exit is tried again). */
	private void reprotect(TradePlan plan, BrokerOrder exit, String what) {
		journal.alert(plan.getUserId(), plan.getId(), exit.getId(), JournalEvent.EXIT_FAILED,
				what + "; the position is still open. " + (plan.isLeg() ? "It has no stop of its own."
						: "Its stop and target are placed again."));
		plan.exitFailed(clock.instant());
		protect(plan, plan.getEntryFillPrice());
	}

	/**
	 * Protects an open position. Held overnight (not MIS) at a broker with GTTs: one two-leg GTT, so
	 * the stop and target last past today's close. Otherwise, or if that GTT cannot be placed: a stop
	 * (SL-M, or SL where the exchange takes no SL-M) and target (LIMIT) order for the day.
	 */
	void protect(TradePlan plan, BigDecimal lastPrice) {
		if (plan.isLeg()) {
			return; // one stop-loss for all legs, watched on their combined profit (StrategyWatch)
		}
		if (plan.getProduct() != Product.MIS && gttBroker(plan.getBrokerCode()).isPresent()) {
			protection.newGtt(plan, GttTrigger.protect(plan, openQuantity(plan), lastPrice, protectionSettings.limitPercent(),
					clock.instant()));
			return;
		}
		dayProtection(plan);
	}

	void dayProtection(TradePlan plan) {
		OrderSide closing = plan.entrySide().opposite();
		OrderType stopType = stopType(plan);
		dispatcher.newOrder(plan, OrderRole.STOP, closing, stopType, stopLimit(plan, stopType, plan.getStopPrice()),
				plan.getStopPrice(), plan.closingOptions());
		dispatcher.newOrder(plan, OrderRole.TARGET, closing, OrderType.LIMIT, plan.getTargetPrice(), null, plan.closingOptions());
	}

	/** A live stop order, or a GTT that may still be at the broker. */
	private boolean isProtected(TradePlan plan) {
		return !live(plan, EnumSet.of(OrderRole.STOP)).isEmpty() || !liveGtts(plan).isEmpty();
	}

	void release(TradePlan plan, BigDecimal pnl) {
		events.publishEvent(new PlanMoney.Released(plan, plan.getBlockedAmount(), pnl, clock.instant()));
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
}
