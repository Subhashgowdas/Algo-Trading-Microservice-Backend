package com.algotrade.marketdata.ticks;

import java.util.Locale;

/**
 * How much Kite sends for an instrument: LTP (last price only), QUOTE (price, volume, OHLC, no
 * depth or open interest) or FULL (all of it, with five levels of depth and timestamps).
 */
public enum Mode {
	LTP, QUOTE, FULL;

	/** Kite's name, e.g. "full". */
	public String wire() {
		return name().toLowerCase(Locale.ROOT);
	}

	public static Mode max(Mode a, Mode b) {
		return a == null ? b : b == null ? a : a.ordinal() >= b.ordinal() ? a : b;
	}

	/** @return QUOTE for null or blank */
	public static Mode parse(String text) {
		if (text == null || text.isBlank()) {
			return QUOTE;
		}
		try {
			return valueOf(text.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("mode is ltp, quote or full");
		}
	}
}
