package com.algotrade.marketdata.candles;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonFormat;

/**
 * One candle, written as a compact array {@code [time, open, high, low, close, volume, oi]}
 * (time in epoch seconds, the candle's start; oi null for instruments without open interest), the
 * shape chart libraries take.
 */
@JsonFormat(shape = JsonFormat.Shape.ARRAY)
public record Candle(long time, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close, long volume,
		Long oi) {

	/** This candle with a later part of the same period folded in. */
	public Candle merge(Candle later) {
		return new Candle(time, open, high.max(later.high), low.min(later.low), later.close,
				Math.max(volume, later.volume), later.oi != null ? later.oi : oi);
	}
}
