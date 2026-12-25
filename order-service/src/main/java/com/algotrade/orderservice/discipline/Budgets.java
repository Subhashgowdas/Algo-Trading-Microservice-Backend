package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.loss;
import static com.algotrade.orderservice.discipline.Amounts.percentOf;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Money limits derived from the rules: all percentages are of deployable capital. Losses already
 * taken and what the open positions can still lose both use up the daily and weekly budgets.
 */
record Budgets(BigDecimal deployable, BigDecimal riskPerTrade, BigDecimal positionCap, BigDecimal dailyLimit,
		BigDecimal dailyRemaining, BigDecimal weeklyLimit, BigDecimal weeklyRemaining) {

	static Budgets of(TradingRules rules, AccountState state) {
		BigDecimal deployable = percentOf(state.capital(), rules.deployablePercent());
		BigDecimal dailyLimit = percentOf(deployable, rules.dailyLossPercent());
		BigDecimal weeklyLimit = percentOf(deployable, rules.weeklyLossPercent());
		BigDecimal dailyRemaining = dailyLimit.subtract(loss(state.realizedToday())).subtract(state.openRisk());
		BigDecimal weeklyRemaining = weeklyLimit.subtract(loss(state.realizedThisWeek())).subtract(state.openRisk());
		return new Budgets(deployable, percentOf(deployable, rules.riskPerTradePercent()),
				percentOf(deployable, rules.maxPositionPercent()), dailyLimit, dailyRemaining, weeklyLimit,
				weeklyRemaining);
	}

	/**
	 * The limit that allows the fewest units, and how many it allows.
	 *
	 * @param perUnit what one unit risks (entry to stop)
	 * @param entry   what one unit is worth (for the largest position)
	 * @param margin  what one unit needs from the free funds (its margin, or its full value)
	 */
	Map.Entry<String, Long> tightest(BigDecimal perUnit, BigDecimal entry, BigDecimal margin, BigDecimal cash) {
		return List.of(
				Map.entry("risk per trade", units(riskPerTrade, perUnit)),
				Map.entry("today's loss limit", units(dailyRemaining, perUnit)),
				Map.entry("this week's loss limit", units(weeklyRemaining, perUnit)),
				Map.entry("largest position", units(positionCap, entry)),
				Map.entry("free funds", margin.signum() == 0 ? Long.MAX_VALUE : units(cash, margin)))
				.stream().min(Comparator.comparingLong(Map.Entry::getValue)).orElseThrow();
	}

	private static long units(BigDecimal budget, BigDecimal perUnit) {
		return budget.signum() <= 0 ? 0 : budget.divide(perUnit, 0, RoundingMode.FLOOR).longValueExact();
	}
}
