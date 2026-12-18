package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * What the engine needs to know about the trader right now, from their recent and open plans.
 *
 * @param capital            funds the trader has at the broker (free cash + money in open positions)
 * @param cash               free cash: what a new position can use
 * @param openPositions      plans waiting for their entry or open
 * @param openRisk           what the open plans lose if every stop is hit
 * @param entriesToday       plans accepted today
 * @param realizedToday      today's closed profit and loss (negative: a loss), for the loss-budget scope
 * @param realizedThisWeek   this week's, for all brokers
 * @param lossStreakToday    losing trades in a row today, the latest first
 * @param lastLossAt         when the latest losing trade closed, or null
 * @param lastExitOfInstrument when the latest position in this plan's instrument closed, or null
 * @param killSwitch         why the kill switch stops new entries, or null when it is off
 */
public record AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
		int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
		Instant lastLossAt, Instant lastExitOfInstrument, String killSwitch) {

	/** Kill switch off. */
	public AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
			int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
			Instant lastLossAt, Instant lastExitOfInstrument) {
		this(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek, lossStreakToday,
				lastLossAt, lastExitOfInstrument, null);
	}

	public AccountState withKillSwitch(String reason) {
		return new AccountState(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek,
				lossStreakToday, lastLossAt, lastExitOfInstrument, reason);
	}
}
