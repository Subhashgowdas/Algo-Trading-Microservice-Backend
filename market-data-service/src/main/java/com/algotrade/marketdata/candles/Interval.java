package com.algotrade.marketdata.candles;

import java.util.Locale;

/**
 * Kite's candle intervals, each with the most days one historical request may cover
 * (kite.trade/docs/connect/v3/historical).
 */
public enum Interval {
	MINUTE("minute", 1, 60),
	THREE_MINUTE("3minute", 3, 100),
	FIVE_MINUTE("5minute", 5, 100),
	TEN_MINUTE("10minute", 10, 100),
	FIFTEEN_MINUTE("15minute", 15, 200),
	THIRTY_MINUTE("30minute", 30, 200),
	SIXTY_MINUTE("60minute", 60, 400),
	DAY("day", 0, 2000);

	private final String wire;
	private final int minutes;
	private final int maxDaysPerRequest;

	Interval(String wire, int minutes, int maxDaysPerRequest) {
		this.wire = wire;
		this.minutes = minutes;
		this.maxDaysPerRequest = maxDaysPerRequest;
	}

	/** Kite's name, e.g. 5minute. */
	public String wire() {
		return wire;
	}

	/** Minutes per candle; 0 for DAY. */
	public int minutes() {
		return minutes;
	}

	public int maxDaysPerRequest() {
		return maxDaysPerRequest;
	}

	public boolean isDay() {
		return this == DAY;
	}

	/** Kite's name (5minute) or ours (FIVE_MINUTE). */
	public static Interval parse(String text) {
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("interval is required");
		}
		String t = text.trim();
		for (Interval i : values()) {
			if (i.wire.equalsIgnoreCase(t) || i.name().equalsIgnoreCase(t)) {
				return i;
			}
		}
		throw new IllegalArgumentException("interval is one of minute, 3minute, 5minute, 10minute, 15minute, 30minute, "
				+ "60minute, day (not " + text.toLowerCase(Locale.ROOT) + ")");
	}
}
