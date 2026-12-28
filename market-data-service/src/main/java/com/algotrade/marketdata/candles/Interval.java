package com.algotrade.marketdata.candles;

import java.util.Locale;

/** The candle intervals, named as the API and the database write them. */
public enum Interval {
	MINUTE("minute", 1),
	THREE_MINUTE("3minute", 3),
	FIVE_MINUTE("5minute", 5),
	TEN_MINUTE("10minute", 10),
	FIFTEEN_MINUTE("15minute", 15),
	THIRTY_MINUTE("30minute", 30),
	SIXTY_MINUTE("60minute", 60),
	DAY("day", 0);

	private final String wire;
	private final int minutes;

	Interval(String wire, int minutes) {
		this.wire = wire;
		this.minutes = minutes;
	}

	/** The name, e.g. 5minute. */
	public String wire() {
		return wire;
	}

	/** Minutes per candle; 0 for DAY. */
	public int minutes() {
		return minutes;
	}

	public boolean isDay() {
		return this == DAY;
	}

	/** 5minute or FIVE_MINUTE. */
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
