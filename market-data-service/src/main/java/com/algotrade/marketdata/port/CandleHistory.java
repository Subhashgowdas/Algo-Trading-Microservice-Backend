package com.algotrade.marketdata.port;

import java.time.LocalDateTime;

import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.Interval;

/** Candles of an instrument, closed days and today (with live ticks folded in). */
public interface CandleHistory {

	/**
	 * Candles starting in [from, to) (exchange time), oldest first; {@code to} null or later than now: up to now.
	 *
	 * @param continuous a future's continuous series
	 * @throws com.algotrade.marketdata.broker.MarketDataException INVALID for a bad range, NOT_FOUND for an unknown
	 *                                                           instrument
	 */
	Candles candles(long userId, String name, Interval interval, LocalDateTime from, LocalDateTime to, boolean continuous);
}
