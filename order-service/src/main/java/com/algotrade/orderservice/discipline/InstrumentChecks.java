package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.money;
import static com.algotrade.orderservice.discipline.Amounts.plain;
import static com.algotrade.orderservice.discipline.Amounts.positive;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link Layer#INSTRUMENT}: the plan's prices make sense together, the instrument is on the broker's
 * list with its prices on the tick, and its contract multiplier is known.
 */
final class InstrumentChecks {

	private InstrumentChecks() {}

	/**
	 * @param entry   the price the entry is judged at (null: unknown)
	 * @param last    the last price (null: unknown)
	 * @param listing the broker's list; null for paper (no listing or tick check then)
	 * @return whether the plan has its shape (stop and target on the right sides of the entry)
	 */
	static boolean add(List<Check> checks, PlanRequest plan, BigDecimal entry, BigDecimal last, Listing listing,
			Contract spec) {
		String shapeProblem = shapeProblem(plan, entry);
		boolean shaped = shapeProblem == null;
		checks.add(shaped
				? Check.pass(CheckCode.PLAN_SHAPE, plan.side() == Side.LONG
						? "Stop below and target above the entry."
						: "Stop above and target below the entry.")
				: Check.fail(CheckCode.PLAN_SHAPE, shapeProblem));
		if (positive(plan.entryTrigger())) {
			checks.add(PriceChecks.trigger(plan.side(), plan.entryTrigger(), plan.entryPrice(), last));
		}
		if (listing != null) {
			checks.add(switch (listing) {
				case Listing.Listed l -> Check.pass(CheckCode.LISTED, plan.instrument() + " is on " + l.broker()
						+ "'s list: tick " + plain(l.tickSize()) + ", lot " + l.lotSize() + ".");
				case Listing.NotListed n -> Check.fail(CheckCode.LISTED, n.reason());
				case Listing.Unavailable u -> Check.fail(CheckCode.LISTED, u.reason());
			});
		}
		if (listing instanceof Listing.Listed listed) {
			Map<String, BigDecimal> prices = new LinkedHashMap<>();
			prices.put("entry", plan.entryPrice());
			prices.put("trigger", plan.entryTrigger());
			prices.put("stop", plan.stopPrice());
			prices.put("target", plan.targetPrice());
			checks.add(PriceChecks.tick(listed.tickSize(), prices, " Use a multiple of " + plain(listed.tickSize()) + "."));
		}
		if (spec.problem() != null) {
			checks.add(Check.fail(CheckCode.MULTIPLIER, spec.problem()));
		} else if (spec.units().compareTo(BigDecimal.ONE) != 0) {
			checks.add(Check.pass(CheckCode.MULTIPLIER, "One quantity is " + plain(spec.units())
					+ " units: risk, value and P&L count them."));
		}
		return shaped;
	}

	private static String shapeProblem(PlanRequest plan, BigDecimal entry) {
		if (plan.entryType().hasLimit() && !positive(plan.entryPrice())) {
			return "A limit entry needs a positive entry price.";
		}
		if (plan.entryType().hasTrigger() && !positive(plan.entryTrigger())) {
			return "A stop-loss entry needs a positive trigger price.";
		}
		if (!positive(entry)) {
			return "A market entry needs a current price.";
		}
		if (!positive(plan.stopPrice()) || !positive(plan.targetPrice())) {
			return "Every plan needs a stop and a target.";
		}
		BigDecimal first = plan.entryType().hasTrigger() ? plan.entryTrigger() : entry;
		if (PriceChecks.shaped(plan.side(), first, entry, plan.stopPrice(), plan.targetPrice())) {
			return null;
		}
		String target = first.compareTo(entry) == 0 ? "it." : "the limit (" + money(entry) + ").";
		String entered = first.compareTo(entry) == 0 ? "the entry (" : "the entry's trigger (";
		return plan.side() == Side.LONG
				? "For a long trade the stop must be below " + entered + money(first) + ") and the target above " + target
				: "For a short trade the stop must be above " + entered + money(first) + ") and the target below " + target;
	}
}
