package com.algotrade.marketdata.stream;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;

/**
 * One instrument's latest state as the browser gets it. Fields the instrument's mode does not carry
 * are left out of the JSON.
 *
 * @param close  the previous day's close; {@code change} is {@code lastPrice − close}
 * @param source STREAM (the broker's live stream) or REST (its quote API: a few seconds behind)
 * @param at     the time the price is of: its last trade, for an instrument seldom traded
 * @param asOf   when it was last known to be the current price; only in reads, not in a stream
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record QuoteView(String instrument, BigDecimal lastPrice, BigDecimal change, BigDecimal changePercent,
		BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, Long volume, BigDecimal averagePrice,
		Long lastQuantity, Long buyQuantity, Long sellQuantity, Long oi, Long oiDayHigh, Long oiDayLow,
		Instant lastTradeTime, List<Tick.Depth> bids, List<Tick.Depth> asks, String mode, String source, Instant at,
		Instant asOf) {

	public static QuoteView of(Instrument instrument, Tick t) {
		return of(instrument, t, null);
	}

	public static QuoteView of(Instrument instrument, Tick t, Instant asOf) {
		BigDecimal change = t.lastPrice() != null && t.close() != null && t.close().signum() > 0
				? Numbers.plain(t.lastPrice().subtract(t.close())) : null;
		BigDecimal pct = change == null ? null
				: Numbers.plain(change.multiply(BigDecimal.valueOf(100)).divide(t.close(), MathContext.DECIMAL64)
						.setScale(2, RoundingMode.HALF_UP));
		boolean index = instrument.isIndex();
		return new QuoteView(instrument.instrument(), t.lastPrice(), change, pct, t.open(), t.high(), t.low(), t.close(),
				index ? null : t.volume(), t.averagePrice(), t.lastQuantity(), t.buyQuantity(), t.sellQuantity(),
				instrument.hasOpenInterest() ? t.oi() : null, instrument.hasOpenInterest() ? t.oiDayHigh() : null,
				instrument.hasOpenInterest() ? t.oiDayLow() : null, t.lastTradeTime(), t.bids(), t.asks(),
				t.mode() == null ? null : t.mode().wire(), t.source(), t.at(), asOf);
	}
}
