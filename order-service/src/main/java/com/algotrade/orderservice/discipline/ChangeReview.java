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

	static List<Check> review(PlanChange c, TradingRules rules, Quote quote, Listing listing, Instant now) {
		List<Check> checks = new ArrayList<>();
		boolean pendingLimit = !c.open() && c.entryType() == EntryType.LIMIT;
		boolean needsPrice = !pendingLimit || c.entryChanged();
		BigDecimal last = quote == null ? null : quote.lastPrice();
		if (needsPrice) {
			checks.add(PriceChecks.freshness(quote, "the instrument", rules, now));
		}
		boolean isLong = c.side() == Side.LONG;
		BigDecimal stop = c.stopAfter();
		BigDecimal target = c.targetAfter();
		// The price the stop and target are judged from: the limit (waiting), else the last price.
		BigDecimal basis = pendingLimit ? c.entryAfter() : last;
		if (basis != null) {
			boolean shaped = isLong ? stop.compareTo(basis) < 0 && target.compareTo(basis) > 0
					: stop.compareTo(basis) > 0 && target.compareTo(basis) < 0;
			String from = pendingLimit ? "the entry " + plain(basis) : "the last price " + plain(basis);
			checks.add(shaped
					? Check.pass(CheckCode.CHANGE_SHAPE, (isLong ? "Stop below and target above " : "Stop above and target below ") + from + ".")
					: Check.fail(CheckCode.CHANGE_SHAPE, (isLong ? "The stop must stay below and the target above "
							: "The stop must stay above and the target below ") + from
							+ (c.open() ? "; to close now, exit instead." : ".")));
		}
		if (pendingLimit && c.entryChanged() && last != null && !c.gttEntry()) {
			checks.add(PriceChecks.band(c.newEntry(), last, rules));
		}
		if (listing instanceof Listing.Listed listed) {
			Map<String, BigDecimal> changed = new LinkedHashMap<>();
			if (c.entryChanged()) {
				changed.put("entry", c.newEntry());
			}
			if (c.stopChanged()) {
				changed.put("stop", c.newStop());
			}
			if (c.targetChanged()) {
				changed.put("target", c.newTarget());
			}
			checks.add(PriceChecks.tick(listed.tickSize(), changed, ""));
		}
		if (c.open()) {
			if (c.stopChanged()) {
				checks.add(stopTighter(c, isLong));
			}
		} else if (basis != null) {
			BigDecimal perUnit = basis.subtract(stop).abs();
			BigDecimal risk = perUnit.multiply(BigDecimal.valueOf(c.quantity())).multiply(c.multiplier())
					.setScale(2, RoundingMode.HALF_UP);
			checks.add(risk.compareTo(c.approvedRisk()) <= 0
					? Check.pass(CheckCode.RISK_NOT_RAISED, "Risk " + money(risk) + " is within the approved "
							+ money(c.approvedRisk()) + ".")
					: Check.fail(CheckCode.RISK_NOT_RAISED, "Risk would be " + money(risk) + ", more than the approved "
							+ money(c.approvedRisk()) + ": cancel and plan again to take more risk."));
			if (pendingLimit && c.entryChanged() && c.entryPrice() != null) {
				BigDecimal value = value(c.newEntry(), c);
				BigDecimal approved = value(c.entryPrice(), c);
				checks.add(value.compareTo(approved) <= 0
						? Check.pass(CheckCode.POSITION_NOT_RAISED, "Position " + money(value) + " is within the approved "
								+ money(approved) + ".")
						: Check.fail(CheckCode.POSITION_NOT_RAISED, "Position would be " + money(value) + ", more than the"
								+ " approved " + money(approved) + ": cancel and plan again to pay more."));
			}
			if (perUnit.signum() > 0) {
				checks.add(PlanChecks.rewardToRisk(target, basis, perUnit, rules));
			}
		}
		return List.copyOf(checks);
	}

	private static BigDecimal value(BigDecimal price, PlanChange c) {
		return price.multiply(BigDecimal.valueOf(c.quantity())).multiply(c.multiplier()).setScale(2, RoundingMode.HALF_UP);
	}

	/** Once open, the stop only moves toward the price: widening it adds risk. */
	private static Check stopTighter(PlanChange c, boolean isLong) {
		boolean tighter = isLong ? c.newStop().compareTo(c.stopPrice()) > 0 : c.newStop().compareTo(c.stopPrice()) < 0;
		return tighter
				? Check.pass(CheckCode.STOP_TIGHTER, "The stop moves from " + plain(c.stopPrice()) + " to "
						+ plain(c.newStop()) + ": less at risk.")
				: Check.fail(CheckCode.STOP_TIGHTER, "A stop only moves toward the price once the position is"
						+ " open (" + (isLong ? "up" : "down") + " from " + plain(c.stopPrice()) + "): widening it adds risk.");
	}
}
