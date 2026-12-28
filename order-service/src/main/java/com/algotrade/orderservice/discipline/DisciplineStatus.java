package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Where the trader stands now: the money limits and how much of each is left, the counters, and
 * why new entries are stopped ({@code halted}; empty: trading is allowed).
 *
 * @param deployablePercent     the trader's capital limit: the share of the funds that may be used (60)
 * @param deployableCapital     the share of the funds that may be used; the rest is the reserve
 * @param usedMargin            what the open positions and waiting entries set aside
 * @param availableMargin       what a new position may still use
 * @param maxPosition           the largest value of one position in shares
 * @param maxUtilization        the most one position may set aside (its margin, an option's premium, or its full value)
 * @param maxSector             the most the positions of one sector may set aside together
 * @param optionPremiumLimit    most premium paid for options bought in a day
 * @param minRewardToRisk       how many times as far as its stop-loss a plan's target has to be
 * @param realizedToday         today's closed profit and loss, as the daily loss limit counts it
 */
public record DisciplineStatus(BigDecimal deployablePercent, BigDecimal deployableCapital, BigDecimal usedMargin,
		BigDecimal availableMargin, BigDecimal maxPosition, BigDecimal maxUtilization, BigDecimal maxSector,
		BigDecimal optionPremiumLimit, BigDecimal optionPremiumRemaining, BigDecimal riskPerTrade, BigDecimal minRewardToRisk, BigDecimal dailyLossLimit,
		BigDecimal dailyLossRemaining, BigDecimal weeklyLossLimit, BigDecimal weeklyLossRemaining,
		BigDecimal realizedToday, int openPositions, int maxOpenPositions, int entriesToday, int maxEntriesPerDay,
		int lossStreakToday, int lossStreakStop, Instant cooldownUntil, List<String> halted) {

	/** The status under {@code rules} of an account in {@code state}, now. */
	static DisciplineStatus of(TradingRules rules, AccountState state, Instant now) {
		Budgets budgets = Budgets.of(rules, state);
		List<String> halted = new ArrayList<>();
		if (state.killSwitch() != null) {
			halted.add("Kill switch is on: " + state.killSwitch());
		}
		if (budgets.dailyRemaining().signum() <= 0) {
			halted.add("Today's loss limit is used up.");
		}
		if (budgets.weeklyRemaining().signum() <= 0) {
			halted.add("This week's loss limit is used up.");
		}
		if (state.lossStreakToday() >= rules.consecutiveLossesStop()) {
			halted.add(state.lossStreakToday() + " losing trades in a row today.");
		}
		if (state.entriesToday() >= rules.maxEntriesPerDay()) {
			halted.add("All entries for today are used.");
		}
		Instant cooldownUntil = state.lastLossAt() == null ? null
				: state.lastLossAt().plus(Duration.ofMinutes(rules.cooldownAfterLossMinutes()));
		if (cooldownUntil != null && !now.isBefore(cooldownUntil)) {
			cooldownUntil = null;
		}
		return new DisciplineStatus(rules.deployablePercent(), budgets.deployable(), state.usedMargin(), budgets.availableMargin(),
				budgets.positionCap(), budgets.utilizationCap(), budgets.sectorCap(), budgets.premiumLimit(), budgets.premiumRemaining().max(BigDecimal.ZERO),
				budgets.riskPerTrade(), rules.minRewardToRisk(), budgets.dailyLimit(),
				budgets.dailyRemaining().max(BigDecimal.ZERO), budgets.weeklyLimit(),
				budgets.weeklyRemaining().max(BigDecimal.ZERO), state.realizedToday(), state.openPositions(), rules.maxOpenPositions(),
				state.entriesToday(), rules.maxEntriesPerDay(), state.lossStreakToday(), rules.consecutiveLossesStop(),
				cooldownUntil, List.copyOf(halted));
	}
}
