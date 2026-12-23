package com.algotrade.marketdata.candles;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

/**
 * Where candles start: Kite counts intraday candles from each exchange's session open (NSE 09:15,
 * so 30-minute candles are 09:15, 09:45, ...; MCX and currencies 09:00), and a day candle at
 * midnight in the exchange's zone.
 */
public final class Sessions {

	private static final LocalTime DEFAULT_OPEN = LocalTime.of(9, 15);

	private final Map<String, LocalTime> open;
	private final ZoneId zone;

	public Sessions(Map<String, LocalTime> open, ZoneId zone) {
		this.open = Map.copyOf(open);
		this.zone = zone;
	}

	public ZoneId zone() {
		return zone;
	}

	/** The start of the candle {@code at} falls in; null before the session opens (pre-open has no candles). */
	public Instant bucket(String exchange, Interval interval, Instant at) {
		ZonedDateTime local = at.atZone(zone);
		LocalDate day = local.toLocalDate();
		if (interval.isDay()) {
			return day.atStartOfDay(zone).toInstant();
		}
		ZonedDateTime sessionOpen = day.atTime(open.getOrDefault(exchange, DEFAULT_OPEN)).atZone(zone);
		long minutes = java.time.Duration.between(sessionOpen, local).toMinutes();
		if (local.isBefore(sessionOpen)) {
			return null;
		}
		long start = Math.floorDiv(minutes, interval.minutes()) * interval.minutes();
		return sessionOpen.plusMinutes(start).toInstant();
	}
}
