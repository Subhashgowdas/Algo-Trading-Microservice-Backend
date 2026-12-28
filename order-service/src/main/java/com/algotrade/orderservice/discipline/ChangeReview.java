package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.money;
import static com.algotrade.orderservice.discipline.Amounts.plain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Whether a plan may take new prices (see {@link DisciplineEngine#reviewChange}): what was approved
 * stays the most that can be lost.
 */
final class ChangeReview {

	private ChangeReview() {}

	static List<Check> review(PlanChange c, TradingRules rules, Quote quote, Listing listing,
			MarketSession market, Instant now) {
		List<Check> checks = new ArrayList<>();
		boolean waiting = c.waiting();
		boolean entryMoves = waiting && c.asked().movesEntry();
		BigDecimal last = quote == null ? null : quote.lastPrice();
		if (!waiting || entryMoves) {
			checks.add(PriceChecks.freshness(quote, "the instrument", rules, market, now));
		}
		PlanPrices after = c.after();
		// The price the risk is counted from: the entry's own while it waits, else the last price.
		BigDecimal basis = waiting ? judged(c, after) : last;
		if (basis != null) {
			checks.add(shape(c, after, basis, waiting));
		}
		if (entryMoves) {
			if (c.entryType().hasTrigger()) {
				// An entry already triggered may still move its limit: only a new trigger is held to the last price.
				checks.add(PriceChecks.trigger(c.side(), after.trigger(), after.entry(), c.asked().trigger() == null ? null : last));
			}
			if (last != null && !c.gttEntry()) {
				PriceChecks.band(c.side(), after.entry(), after.trigger(), last, rules).ifPresent(checks::add);
			}
		}
		if (listing instanceof Listing.Listed listed) {
			checks.add(PriceChecks.tick(listed.tickSize(), named(c.asked()), ""));
		}
		if (c.open()) {
			if (c.asked().stop() != null) {
				checks.add(stopTighter(c));
			}
		} else if (basis != null) {
			whileWaiting(checks, c, after, basis, entryMoves, rules);
		}
		return List.copyOf(checks);
	}

	private static BigDecimal judged(PlanChange c, PlanPrices prices) {
		return c.entryType().judgedAt(prices.entry(), prices.trigger(), null);
	}

	private static Check shape(PlanChange c, PlanPrices after, BigDecimal basis, boolean waiting) {
		boolean isLong = c.side() == Side.LONG;
		BigDecimal first = waiting && c.entryType().hasTrigger() ? after.trigger() : basis; // the first price it may fill at
		boolean shaped = PriceChecks.shaped(c.side(), first, basis, after.stop(), after.target());
		String from = (waiting ? "the entry " : "the last price ") + plain(basis);
		return shaped
				? Check.pass(CheckCode.CHANGE_SHAPE, (isLong ? "Stop below and target above " : "Stop above and target below ") + from + ".")
				: Check.fail(CheckCode.CHANGE_SHAPE, (isLong ? "The stop must stay below and the target above "
						: "The stop must stay above and the target below ") + from
						+ (c.open() ? "; to close now, exit instead." : "."));
	}

	/** While the entry waits: no more risk, no more money, and still worth taking. */
	private static void whileWaiting(List<Check> checks, PlanChange c, PlanPrices after, BigDecimal basis,
			boolean entryMoves, TradingRules rules) {
		BigDecimal perUnit = basis.subtract(after.stop()).abs();
		BigDecimal risk = value(perUnit, c);
		checks.add(risk.compareTo(c.approvedRisk()) <= 0
				? Check.pass(CheckCode.RISK_NOT_RAISED, "Risk " + money(risk) + " is within the approved "
						+ money(c.approvedRisk()) + ".")
				: Check.fail(CheckCode.RISK_NOT_RAISED, "Risk would be " + money(risk) + ", more than the approved "
						+ money(c.approvedRisk()) + ": cancel and plan again to take more risk."));
		BigDecimal before = judged(c, c.now());
		if (entryMoves && before != null) {
			BigDecimal value = value(basis, c);
			BigDecimal approved = value(before, c);
			checks.add(value.compareTo(approved) <= 0
					? Check.pass(CheckCode.POSITION_NOT_RAISED, "Position " + money(value) + " is within the approved "
							+ money(approved) + ".")
					: Check.fail(CheckCode.POSITION_NOT_RAISED, "Position would be " + money(value) + ", more than the"
							+ " approved " + money(approved) + ": cancel and plan again to pay more."));
		}
		if (perUnit.signum() > 0) {
			checks.add(PlanChecks.rewardToRisk(after.target(), basis, perUnit, rules));
		}
	}

	private static BigDecimal value(BigDecimal perUnit, PlanChange c) {
		return perUnit.multiply(BigDecimal.valueOf(c.quantity())).multiply(c.multiplier()).setScale(2, RoundingMode.HALF_UP);
	}

	/** The prices that change, as messages name them. */
	private static Map<String, BigDecimal> named(PlanPrices asked) {
		Map<String, BigDecimal> named = new LinkedHashMap<>();
		named.put("entry", asked.entry());
		named.put("trigger", asked.trigger());
		named.put("stop", asked.stop());
		named.put("target", asked.target());
		return named;
	}

	/** Once open, the stop only moves toward the price: widening it adds risk. */
	private static Check stopTighter(PlanChange c) {
		boolean isLong = c.side() == Side.LONG;
		BigDecimal stop = c.asked().stop();
		BigDecimal before = c.now().stop();
		boolean tighter = isLong ? stop.compareTo(before) > 0 : stop.compareTo(before) < 0;
		return tighter
				? Check.pass(CheckCode.STOP_TIGHTER, "The stop moves from " + plain(before) + " to " + plain(stop)
						+ ": less at risk.")
				: Check.fail(CheckCode.STOP_TIGHTER, "A stop only moves toward the price once the position is"
						+ " open (" + (isLong ? "up" : "down") + " from " + plain(before) + "): widening it adds risk.");
	}
}
