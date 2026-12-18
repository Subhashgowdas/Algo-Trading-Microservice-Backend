package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Where the trader stands now: the money limits and how much of each is left, the counters, and
 * why new entries are stopped ({@code halted}; empty: trading is allowed).
 */
public record DisciplineStatus(BigDecimal deployableCapital, BigDecimal riskPerTrade, BigDecimal dailyLossLimit,
		BigDecimal dailyLossRemaining, BigDecimal weeklyLossLimit, BigDecimal weeklyLossRemaining, int openPositions,
		int maxOpenPositions, int entriesToday, int maxEntriesPerDay, int lossStreakToday, int lossStreakStop,
		Instant cooldownUntil, List<String> halted) {}
