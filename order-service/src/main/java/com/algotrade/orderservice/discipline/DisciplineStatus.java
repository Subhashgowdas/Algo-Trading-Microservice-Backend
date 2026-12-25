package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Where the trader stands now: the money limits and how much of each is left, the counters, and
 * why new entries are stopped ({@code halted}; empty: trading is allowed).
 */
public record DisciplineStatus(BigDecimal deployableCapital, BigDecimal riskPerTrade, BigDecimal dailyLossLimit,
		BigDecimal dailyLossRemaining, BigDecimal weeklyLossLimit, BigDecimal weeklyLossRemaining, int openPositions,
		int maxOpenPositions, int entriesToday, int maxEntriesPerDay, int lossStreakToday, int lossStreakStop,
		Instant cooldownUntil, List<String> halted) {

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
		return new DisciplineStatus(budgets.deployable(), budgets.riskPerTrade(), budgets.dailyLimit(),
				budgets.dailyRemaining().max(BigDecimal.ZERO), budgets.weeklyLimit(),
				budgets.weeklyRemaining().max(BigDecimal.ZERO), state.openPositions(), rules.maxOpenPositions(),
				state.entriesToday(), rules.maxEntriesPerDay(), state.lossStreakToday(), rules.consecutiveLossesStop(),
				cooldownUntil, List.copyOf(halted));
	}
}
