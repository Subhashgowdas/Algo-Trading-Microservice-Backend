package com.algotrade.marketdata.port;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.instruments.Instrument;

/** A broker's historical candles, as the broker gives them. */
public interface CandleSource {

	/** The most days one request may cover. */
	int maxDays(Interval interval);

	/** The first day the user's plan has candles of; earlier days are not asked for. */
	default LocalDate earliest(long userId, Interval interval, LocalDate today) {
		return LocalDate.MIN;
	}

	/**
	 * Candles from {@code from} to {@code to} (exchange time), in one request; empty when there are none.
	 *
	 * @param continuous a future's continuous series
	 */
	List<Candle> candles(long userId, Instrument instrument, Interval interval, boolean continuous, LocalDateTime from,
			LocalDateTime to);
}
