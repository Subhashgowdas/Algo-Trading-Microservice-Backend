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
 *
 * @param availableMargin what a new position may still use: deployable capital less the margin in use, and
 *                        never more than the free cash. The rest of the funds is the reserve, out of reach.
 * @param positionCap     largest value of one position in shares, whatever margin it needs
 * @param utilizationCap  most one position may set aside (its margin, an option's premium, or the full value)
 * @param sectorCap       most the positions of one sector may set aside together
 * @param sectorRemaining what a new position in the plan's sector may still set aside
 * @param premiumLimit    most premium paid for options bought in a day
 * @param held            the position the plan adds to: the limits of one position have that much less room
 */
record Budgets(BigDecimal deployable, BigDecimal availableMargin, BigDecimal riskPerTrade, BigDecimal positionCap,
		BigDecimal utilizationCap, BigDecimal sectorCap, BigDecimal sectorRemaining,
		BigDecimal dailyLimit, BigDecimal dailyRemaining, BigDecimal weeklyLimit, BigDecimal weeklyRemaining,
		BigDecimal premiumLimit, BigDecimal premiumRemaining, HeldPosition held) {

	/** For a new position of its own. */
	static Budgets of(TradingRules rules, AccountState state) {
		return of(rules, state, HeldPosition.NONE);
	}

	static Budgets of(TradingRules rules, AccountState state, HeldPosition held) {
		BigDecimal deployable = percentOf(state.capital(), rules.deployablePercent());
		BigDecimal dailyLimit = percentOf(deployable, rules.dailyLossPercent());
		BigDecimal weeklyLimit = percentOf(deployable, rules.weeklyLossPercent());
		BigDecimal dailyRemaining = dailyLimit.subtract(loss(state.realizedToday())).subtract(state.openRisk());
		BigDecimal weeklyRemaining = weeklyLimit.subtract(loss(state.realizedThisWeek())).subtract(state.openRisk());
		BigDecimal available = deployable.subtract(state.usedMargin()).min(state.cash()).max(BigDecimal.ZERO);
		BigDecimal premiumLimit = percentOf(deployable, rules.optionPremiumPercent());
		BigDecimal sectorCap = percentOf(deployable, rules.maxSectorPercent());
		return new Budgets(deployable, available, percentOf(deployable, rules.riskPerTradePercent()),
				percentOf(deployable, rules.maxPositionPercent()), percentOf(deployable, rules.maxUtilizationPercent()),
				sectorCap, sectorCap.subtract(state.sector().margin()),
				dailyLimit, dailyRemaining, weeklyLimit,
				weeklyRemaining, premiumLimit, premiumLimit.subtract(state.options().premiumToday()), held);
	}

	/**
	 * The limit that allows the fewest units, and how many it allows.
	 *
	 * @param perUnit what one unit risks (entry to stop); zero without a stop: the risk limits do not count
	 * @param entry   what one unit is worth (an option's premium)
	 * @param shares  whether the position size limit counts: it is for shares
	 * @param margin  what one unit sets aside (its margin, or its full value)
	 * @param premium whether the entry pays an option's premium (then the day's premium limit counts)
	 * @param sector  whether the plan's sector is known (then the sector's limit counts)
	 */
	Map.Entry<String, Long> tightest(BigDecimal perUnit, BigDecimal entry, boolean shares, BigDecimal margin,
			boolean premium, boolean sector) {
		return List.of(
				Map.entry("risk per trade", units(riskPerTrade.subtract(held.risk()), perUnit)),
				Map.entry("today's loss limit", units(dailyRemaining, perUnit)),
				Map.entry("this week's loss limit", units(weeklyRemaining, perUnit)),
				Map.entry("maximum position size", shares ? units(positionCap.subtract(held.value()), entry) : Long.MAX_VALUE),
				Map.entry("maximum capital utilization", units(utilizationCap.subtract(held.margin()), margin)),
				Map.entry("one sector", sector ? units(sectorRemaining, margin) : Long.MAX_VALUE),
				Map.entry("available margin", units(availableMargin, margin)),
				Map.entry("option premium per day", premium ? units(premiumRemaining, entry) : Long.MAX_VALUE))
				.stream().min(Comparator.comparingLong(Map.Entry::getValue)).orElseThrow();
	}

	private static long units(BigDecimal budget, BigDecimal perUnit) {
		return perUnit.signum() == 0 ? Long.MAX_VALUE : budget.signum() <= 0 ? 0
				: budget.divide(perUnit, 0, RoundingMode.FLOOR).longValueExact();
	}
}
