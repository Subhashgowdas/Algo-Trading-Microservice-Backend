package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * "No plan, no order": decides whether a trade plan may be placed, and how big it may be.
 * <p>
 * Pure: the same plan, rules, account state, price and time always give the same decision. Nothing
 * here reads a database or a clock, so every rule is tested directly and a decision can be
 * replayed from what was stored with it. Every check runs and is reported, so a refusal lists
 * everything to fix at once, not just the first problem.
 * <p>
 * The checks run layer by layer ({@link Layer}): {@link SafetyChecks}, {@link InstrumentChecks},
 * {@link CapitalChecks}, {@link PlanChecks} and {@link BehaviourChecks}. A change to a plan is
 * reviewed by {@link ChangeReview}.
 */
public final class DisciplineEngine {

	private DisciplineEngine() {}

	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Instant now) {
		return decide(plan, rules, state, quote, null, now);
	}

	/**
	 * @param listing what the broker's instrument list says about the instrument; null for paper,
	 *                which has no list (then the listing, tick and lot checks are not made)
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Instant now) {
		return decide(plan, rules, state, quote, listing, null, now);
	}

	/**
	 * @param intraday today's times for an intraday (MIS) plan on its exchange; null otherwise, and
	 *                 for an MIS plan on an exchange with no square-off time known (then it fails)
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Intraday intraday, Instant now) {
		return decide(plan, rules, state, quote, listing, intraday, Contract.PLAIN, now);
	}

	/**
	 * @param contract the contract's multiplier and freeze limit at the broker ({@link Contract#PLAIN}: units of
	 *                 1, no limit kept). Risk, value and funds count price x quantity x multiplier; a quantity
	 *                 above the freeze limit is refused and sizing stops at it, so every stop, target and exit
	 *                 can go out as one order.
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Intraday intraday, Contract contract, Instant now) {
		return decide(plan, rules, state, quote, listing, intraday, contract, Margin.FULL_VALUE, now);
	}

	/**
	 * @param margin what the broker blocks for the entry ({@link Margin#FULL_VALUE}: its full value). The funds
	 *               check and sizing by available margin use it; what the plan sets aside is that much.
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Intraday intraday, Contract contract, Margin margin, Instant now) {
		return decide(plan, rules, state, quote, listing, intraday, null, contract, margin, now);
	}

	/** @param market whether the instrument's exchange trades now; null: its hours are not known, and not checked */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Intraday intraday, MarketSession market, Contract contract, Margin margin, Instant now) {
		Contract spec = contract == null ? Contract.PLAIN : contract;
		BigDecimal last = quote == null ? null : quote.lastPrice();
		BigDecimal entry = plan.judgedPrice(last);
		int lot = listing instanceof Listing.Listed listed ? listed.lotSize() : 1;

		List<Check> checks = new ArrayList<>();
		SafetyChecks.add(checks, plan, rules, state, quote, entry, intraday, market, now);
		boolean shaped = InstrumentChecks.add(checks, plan, entry, last, listing, spec);
		CapitalChecks.Sized sized = CapitalChecks.add(checks, plan, rules, state, entry, shaped, lot, spec,
				margin == null ? Margin.FULL_VALUE : margin);
		if (shaped) {
			checks.add(PlanChecks.rewardToRisk(plan.targetPrice(), entry, entry.subtract(plan.stopPrice()).abs(), rules));
		}
		BehaviourChecks.add(checks, plan, rules, state, now);

		boolean approved = checks.stream().allMatch(Check::passed);
		return new Decision(approved, sized.quantity(), entry, sized.risk().setScale(2, RoundingMode.HALF_UP),
				List.copyOf(checks), spec.units(), sized.contractValue(), sized.blocked(), sized.largest());
	}

	/**
	 * The most of an instrument the money limits allow at {@code price}, before there is a stop (the margin
	 * calculator): the available margin, the position size (shares) and capital utilization limits, its sector, the
	 * option premium and the freeze limit.
	 *
	 * @param lot the broker's lot size (1: none)
	 */
	public static Decision.Largest affordable(TradingRules rules, AccountState state, String instrument, Side side, BigDecimal price, int lot,
			Contract contract, Margin margin) {
		return CapitalChecks.affordable(rules, state, instrument, side, price, lot, contract == null ? Contract.PLAIN : contract, margin);
	}

	/**
	 * Whether a plan may take new prices. A change may lower the risk or the money set aside, never
	 * raise them: what was approved stays the most that can be lost. While the entry waits, the plan
	 * must still have its shape and its reward to risk; once open, the stop only tightens, and stop
	 * and target must stay on their side of the last price (else they would fill at once: use exit).
	 *
	 * @param listing the broker's list (tick); null for paper
	 * @param market  as for a plan
	 */
	public static List<Check> reviewChange(PlanChange change, TradingRules rules, Quote quote, Listing listing,
			MarketSession market, Instant now) {
		return ChangeReview.review(change, rules, quote, listing, market, now);
	}

	/**
	 * Decides whether a strategy may be placed, judged as one trade.
	 *
	 * @param margin   what all legs need together, as one unit ({@link Margin#of})
	 * @param intraday as for a plan
	 * @param market   as for a plan
	 */
	public static StrategyDecision decide(StrategyRequest strategy, TradingRules rules, AccountState state, Margin margin,
			Intraday intraday, MarketSession market, Instant now) {
		return StrategyChecks.decide(strategy, rules, state, margin, intraday, market, now);
	}

	/** Where the trader stands against today's limits, for the trading screen. */
	public static DisciplineStatus status(TradingRules rules, AccountState state, Instant now) {
		return DisciplineStatus.of(rules, state, now);
	}
}
