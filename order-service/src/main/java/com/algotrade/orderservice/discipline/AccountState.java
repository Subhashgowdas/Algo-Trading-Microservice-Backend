package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * What the engine needs to know about the trader right now, from their recent and open plans.
 *
 * @param capital            funds the trader has at the broker (free cash + money in open positions)
 * @param cash               free cash: what a new position can use
 * @param openPositions      positions open or waiting for their entry; several orders for one instrument and side are one
 * @param openRisk           what the open plans lose if every stop is hit
 * @param entriesToday       plans accepted today
 * @param realizedToday      today's closed profit and loss (negative: a loss), for the loss-budget scope
 * @param realizedThisWeek   this week's, for all brokers
 * @param lossStreakToday    losing trades in a row today, the latest first
 * @param lastLossAt         when the latest losing trade closed, or null
 * @param lastExitOfInstrument when the latest position in this plan's instrument closed, or null
 * @param killSwitch         why the kill switch stops new entries, or null when it is off
 * @param options            the trader's options at the broker, for the option rules
 * @param sector             what is already in the plan's sector there
 * @param held               by side, what the trader already has in the plan's instrument there
 */
public record AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
		int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
		Instant lastLossAt, Instant lastExitOfInstrument, String killSwitch, OptionUse options, SectorUse sector,
		Map<Side, HeldPosition> held) {

	public AccountState {
		held = Map.copyOf(held);
	}

	/** Nothing held in the plan's instrument. */
	public AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
			int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
			Instant lastLossAt, Instant lastExitOfInstrument, String killSwitch, OptionUse options, SectorUse sector) {
		this(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek, lossStreakToday,
				lastLossAt, lastExitOfInstrument, killSwitch, options, sector, Map.of());
	}

	/** No sector known. */
	public AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
			int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
			Instant lastLossAt, Instant lastExitOfInstrument, String killSwitch, OptionUse options) {
		this(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek, lossStreakToday,
				lastLossAt, lastExitOfInstrument, killSwitch, options, SectorUse.NONE);
	}

	/** No options, no sector. */
	public AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
			int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
			Instant lastLossAt, Instant lastExitOfInstrument, String killSwitch) {
		this(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek, lossStreakToday,
				lastLossAt, lastExitOfInstrument, killSwitch, OptionUse.NONE);
	}

	/** No options, kill switch off. */
	public AccountState(BigDecimal capital, BigDecimal cash, int openPositions, BigDecimal openRisk,
			int entriesToday, BigDecimal realizedToday, BigDecimal realizedThisWeek, int lossStreakToday,
			Instant lastLossAt, Instant lastExitOfInstrument) {
		this(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek, lossStreakToday,
				lastLossAt, lastExitOfInstrument, null);
	}

	public AccountState withKillSwitch(String reason) {
		return new AccountState(capital, cash, openPositions, openRisk, entriesToday, realizedToday, realizedThisWeek,
				lossStreakToday, lastLossAt, lastExitOfInstrument, reason, options, sector, held);
	}

	/** The position a plan on {@code side} adds to; {@link HeldPosition#NONE}: it opens one. */
	HeldPosition heldOn(Side side) {
		return held.getOrDefault(side, HeldPosition.NONE);
	}

	/** Money already in positions: what the trader has at the broker, less what is free. */
	BigDecimal usedMargin() {
		return capital.subtract(cash);
	}
}
