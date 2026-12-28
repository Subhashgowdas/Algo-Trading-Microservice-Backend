package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.discipline.StrategyDecision;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.paper.PaperAccount;

/**
 * An option strategy from its decision to its close: all legs or none.
 * <ul>
 *   <li><b>Placing</b>: the bought legs go first; the sold ones follow once those have filled, so the broker
 *       always sees the hedge. A leg refused, or not filled in time, closes the strategy again.</li>
 *   <li><b>Closing</b>: the sold legs first; the bought ones once those are closed, so nothing sold is ever left
 *       uncovered. A leg whose exit fails is tried again after a while.</li>
 * </ul>
 * Each leg's orders are the {@link PlanLifecycle}'s; it reports every leg that moved to {@link #legMoved}.
 */
final class StrategyLifecycle extends OrderPart {

	/** Doublings of the wait between two tries to close a leg: 8 times the first at most. */
	private static final int SLOWEST_RETRY = 3;

	/** @param strategyId null: refused; {@code decision} null: placed before with this client key */
	record Placed(Long strategyId, StrategyDecision decision) {}

	StrategyLifecycle(OrderTools tools) {
		super(tools);
	}

	// ---------------------------------------------------------------- placing

	Placed place(long userId, StrategyDraft draft, String clientKey, Function<PaperAccount, StrategyDecision> decider) {
		TradingMode mode = TradingMode.of(draft.brokerCode());
		return ModeContext.call(mode, () -> drive(() -> {
			locks.lock(userId);
			PaperAccount account = mode == TradingMode.PAPER ? accounts.locked(userId) : null;
			Optional<OptionStrategy> seen = strategies.findByUserIdAndClientKey(userId, clientKey);
			if (seen.isPresent()) {
				return new Placed(seen.get().getId(), null);
			}
			requireReady();
			StrategyDecision decision = decider.apply(account);
			if (!decision.approved()) {
				return new Placed(null, decision);
			}
			Instant now = clock.instant();
			OptionStrategy strategy = strategies.save(OptionStrategy.placed(userId, draft, decision, clientKey,
					now.plus(strategySettings.fillWait()), now));
			List<TradePlan> legs = accept(strategy, draft, decision, now);
			enter(entriesDue(legs));
			return new Placed(strategy.getId(), decision);
		}));
	}

	/** Each leg becomes a plan that sets aside its share of the strategy's margin and risk. */
	private List<TradePlan> accept(OptionStrategy strategy, StrategyDraft draft, StrategyDecision decision, Instant now) {
		List<BigDecimal> margins = split(decision.margin(), draft.legs().stream().map(StrategyDraft.Leg::ownMargin).toList());
		List<BigDecimal> risks = evenly(decision.risk(), draft.legs().size());
		List<TradePlan> legs = new ArrayList<>();
		for (int i = 0; i < draft.legs().size(); i++) {
			StrategyDraft.Leg leg = draft.legs().get(i);
			TradePlan plan = TradePlan.decided(strategy.getUserId(), leg.request(), new Decision(true,
					leg.request().quantity(), leg.request().entryPrice(), risks.get(i), List.of(), leg.units(), null, margins.get(i),
					null), now);
			plan.keep(leg.facts());
			plan.partOf(strategy.getId());
			plans.save(plan);
			journal.plan(plan, JournalEvent.PLAN_ACCEPTED, plan.getSide() + " " + plan.getQuantity() + " "
					+ plan.getInstrument() + ", a leg of " + strategy.getName() + ".");
			events.publishEvent(new PlanMoney.Blocked(plan, plan.getBlockedAmount(), now));
			legs.add(plan);
		}
		return legs;
	}

	/** The legs whose entry can go now: the bought ones; the sold ones once every bought one has filled. */
	private List<TradePlan> entriesDue(List<TradePlan> legs) {
		boolean hedged = legs.stream().filter(leg -> leg.getSide() == Side.LONG)
				.allMatch(leg -> leg.getStatus() == PlanStatus.OPEN);
		return legs.stream().filter(leg -> leg.getStatus() == PlanStatus.PENDING_ENTRY)
				.filter(leg -> hedged || leg.getSide() == Side.LONG).filter(this::unsent).toList();
	}

	private boolean unsent(TradePlan leg) {
		return orders.findByPlanIdOrderById(leg.getId()).isEmpty();
	}

	private void enter(List<TradePlan> legs) {
		legs.forEach(leg -> dispatcher.newOrder(leg, OrderRole.ENTRY, leg.entrySide(), OrderType.of(leg.getEntryType()),
				leg.getEntryPrice(), null, leg.entryOptions()));
	}

	// ---------------------------------------------------------------- what its legs do

	/** A leg filled, closed or failed (in its transaction, under the user's lock). */
	void legMoved(TradePlan leg) {
		if (leg.getStrategyId() == null) {
			return;
		}
		OptionStrategy strategy = strategies.findById(leg.getStrategyId()).orElseThrow();
		List<TradePlan> legs = legsOf(strategy);
		Instant now = clock.instant();
		switch (strategy.getStatus()) {
			case PLACING -> {
				Optional<TradePlan> lost = legs.stream()
						.filter(one -> one.getStatus() != PlanStatus.PENDING_ENTRY && one.getStatus() != PlanStatus.OPEN).findFirst();
				if (lost.isPresent()) {
					startClosing(strategy, legs, ExitReason.UNWOUND, lost.get().getInstrument()
							+ (lost.get().getStatus() == PlanStatus.CLOSED ? " was closed" : " was not filled")
							+ (lost.get().getStatusMessage() == null ? "" : " (" + lost.get().getStatusMessage() + ")")
							+ ": the strategy is not opened, and what had filled is closed.");
				} else if (legs.stream().allMatch(one -> one.getStatus() == PlanStatus.OPEN)) {
					strategy.opened(now);
					journal.plan(leg, JournalEvent.STRATEGY_OPENED, "Every leg of " + strategy.getName() + " has filled.");
				} else {
					enter(entriesDue(legs));
				}
			}
			case OPEN -> endIfDone(strategy, legs, leg);
			case CLOSING -> {
				endIfDone(strategy, legs, leg);
				if (strategy.getStatus() == StrategyStatus.CLOSING) {
					closeLegs(strategy, legs);
				}
			}
			case CLOSED, FAILED -> {
				// a late update of a leg that is done
			}
		}
	}

	private void endIfDone(OptionStrategy strategy, List<TradePlan> legs, TradePlan last) {
		if (legs.stream().noneMatch(leg -> leg.getStatus().isActive())) {
			strategy.ended(last.getExitReason(), clock.instant());
			journal.plan(last, JournalEvent.STRATEGY_CLOSED, strategy.getName() + " is closed"
					+ (strategy.getStatus() == StrategyStatus.FAILED ? "; it was never open as a whole." : "."));
		}
	}

	// ---------------------------------------------------------------- closing

	/** Closes every leg, as the trader asks (one being closed already: what is left of it is tried again now). */
	void exit(long userId, long strategyId) {
		drive(() -> {
			locks.lock(userId);
			requireReady();
			OptionStrategy strategy = findStrategy(userId, strategyId);
			switch (strategy.getStatus()) {
				case PLACING, OPEN -> startClosing(strategy, legsOf(strategy), ExitReason.MANUAL, "Closed by you.");
				case CLOSING -> closeLegs(strategy, legsOf(strategy)); // tried again now
				case CLOSED, FAILED -> throw new TradingException(TradingError.NOT_OPEN, strategy.getName() + " is not open.");
			}
			return null;
		});
	}

	/** Closes an open strategy whose combined profit reached its stop-loss or target. */
	void reached(long strategyId, ExitReason why, String message) {
		drive(() -> {
			OptionStrategy strategy = lockedStrategy(strategyId);
			if (strategy != null && strategy.getStatus() == StrategyStatus.OPEN) {
				startClosing(strategy, legsOf(strategy), why, message);
			}
			return null;
		});
	}

	/** Not whole in time: closed again. Closing, with a leg left: tried again. */
	void overdue(long strategyId) {
		drive(() -> {
			OptionStrategy strategy = lockedStrategy(strategyId);
			Instant now = clock.instant();
			if (strategy == null || strategy.getDueAt() == null || now.isBefore(strategy.getDueAt())) {
				return null;
			}
			List<TradePlan> legs = legsOf(strategy);
			if (strategy.getStatus() == StrategyStatus.PLACING) {
				String waiting = legs.stream().filter(leg -> leg.getStatus() == PlanStatus.PENDING_ENTRY)
						.map(TradePlan::getInstrument).reduce((a, b) -> a + ", " + b).orElse("a leg");
				startClosing(strategy, legs, ExitReason.UNWOUND, waiting + " did not fill in "
						+ strategySettings.fillWait().toSeconds() + " s: the strategy is not opened, and what had filled is closed.");
			} else {
				closeLegs(strategy, legs);
				if (strategy.getStatus() == StrategyStatus.CLOSING) {
					strategy.retryAt(now.plus(strategySettings.retryAfter().multipliedBy(1L << exitsTried(legs))), now);
				}
			}
			return null;
		});
	}

	/** How often the leg tried most was tried, up to {@link #SLOWEST_RETRY}: each retry waits twice as long. */
	private int exitsTried(List<TradePlan> legs) {
		long most = legs.stream().filter(leg -> leg.getStatus() == PlanStatus.OPEN)
				.mapToLong(leg -> orders.findByPlanIdOrderById(leg.getId()).stream()
						.filter(order -> order.getRole() == OrderRole.EXIT).count()).max().orElse(0);
		return (int) Math.min(most, SLOWEST_RETRY);
	}

	/**
	 * Closes the strategy {@code leg} is part of (in the caller's transaction, under the user's lock).
	 *
	 * @return false when it is closing already
	 */
	boolean closeWhole(TradePlan leg, ExitReason why, String message) {
		OptionStrategy strategy = strategies.findById(leg.getStrategyId()).orElseThrow();
		if (strategy.getStatus() != StrategyStatus.PLACING && strategy.getStatus() != StrategyStatus.OPEN) {
			return false;
		}
		startClosing(strategy, legsOf(strategy), why, message);
		return true;
	}

	private void startClosing(OptionStrategy strategy, List<TradePlan> legs, ExitReason why, String message) {
		Instant now = clock.instant();
		strategy.closing(why, message, now.plus(strategySettings.retryAfter()), now);
		TradePlan first = legs.getFirst();
		if (why == ExitReason.UNWOUND) {
			journal.alert(strategy.getUserId(), first.getId(), null, JournalEvent.STRATEGY_FAILED, strategy.getName() + ": "
					+ message);
		} else {
			journal.plan(first, JournalEvent.STRATEGY_CLOSING, strategy.getName() + ": " + message);
		}
		closeLegs(strategy, legs);
	}

	/** What can go now: entries still waiting, then the sold legs, then the bought ones once nothing sold is left. */
	private void closeLegs(OptionStrategy strategy, List<TradePlan> legs) {
		for (TradePlan leg : legs) {
			if (leg.getStatus() == PlanStatus.PENDING_ENTRY) {
				lifecycle.dropEntry(leg, strategy.getStatusMessage());
			}
		}
		boolean soldLeft = legs.stream().anyMatch(leg -> leg.getSide() == Side.SHORT && leg.getStatus().isActive());
		legs.stream().filter(leg -> leg.getStatus() == PlanStatus.OPEN && !leg.isExitRequested())
				.filter(leg -> leg.getSide() == Side.SHORT || !soldLeft)
				.forEach(leg -> lifecycle.startExit(leg, strategy.getExitReason()));
		if (strategy.getStatus() == StrategyStatus.CLOSING) {
			endIfDone(strategy, legs, legs.getLast()); // nothing of it had reached the broker
		}
	}

	// ---------------------------------------------------------------- its stop-loss and target

	/** A change may lower what the strategy risks, never raise it. */
	void change(long userId, long strategyId, BigDecimal stopLoss, BigDecimal target) {
		drive(() -> {
			locks.lock(userId);
			OptionStrategy strategy = findStrategy(userId, strategyId);
			if (strategy.getStatus() != StrategyStatus.PLACING && strategy.getStatus() != StrategyStatus.OPEN) {
				throw new TradingException(TradingError.NOT_OPEN, strategy.getName() + " is not open.");
			}
			BigDecimal risk = strategy.riskWith(stopLoss);
			if (risk == null) {
				throw new TradingException(TradingError.CHANGE_REFUSED, "The loss of " + strategy.getName()
						+ " is not limited, so it needs a stop-loss.");
			}
			if (risk.compareTo(strategy.getRiskAmount()) > 0) {
				throw new TradingException(TradingError.CHANGE_REFUSED, "A change may lower the risk, never raise it: ₹" + risk
						+ " is more than the ₹" + strategy.getRiskAmount() + " it risks now.");
			}
			Instant now = clock.instant();
			strategy.exitsAt(stopLoss, target, now);
			List<TradePlan> legs = legsOf(strategy);
			List<BigDecimal> risks = evenly(risk, legs.size());
			for (int i = 0; i < legs.size(); i++) {
				legs.get(i).riskShare(risks.get(i), now);
			}
			journal.plan(legs.getFirst(), JournalEvent.STRATEGY_CHANGED, strategy.getName() + ": stop-loss "
					+ (stopLoss == null ? "none" : "₹" + stopLoss) + ", target " + (target == null ? "none" : "₹" + target) + ".");
			return null;
		});
	}

	// ---------------------------------------------------------------- helpers

	List<TradePlan> legsOf(OptionStrategy strategy) {
		return plans.findByStrategyIdOrderById(strategy.getId());
	}

	private OptionStrategy findStrategy(long userId, long strategyId) {
		return strategies.findByIdAndUserId(strategyId, userId).orElseThrow(() -> new TradingException(
				TradingError.STRATEGY_NOT_FOUND, "No strategy " + strategyId));
	}

	/** The strategy, after taking its user's lock (null if it does not exist). */
	private OptionStrategy lockedStrategy(long strategyId) {
		Long userId = strategies.userIdOf(strategyId).orElse(null);
		if (userId == null) {
			return null;
		}
		locks.lock(userId);
		return strategies.findById(strategyId).orElseThrow();
	}

	private static List<BigDecimal> evenly(BigDecimal total, int parts) {
		return split(total, Collections.nCopies(parts, BigDecimal.ONE));
	}

	/** {@code total} in shares that follow {@code weights}, to the paisa; the last one takes what rounding leaves. */
	static List<BigDecimal> split(BigDecimal total, List<BigDecimal> weights) {
		BigDecimal sum = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
		if (sum.signum() <= 0) {
			return evenly(total, weights.size());
		}
		List<BigDecimal> shares = new ArrayList<>();
		BigDecimal left = total;
		for (int i = 0; i < weights.size() - 1; i++) {
			BigDecimal share = total.multiply(weights.get(i)).divide(sum, 2, RoundingMode.DOWN);
			shares.add(share);
			left = left.subtract(share);
		}
		shares.add(left);
		return shares;
	}
}
