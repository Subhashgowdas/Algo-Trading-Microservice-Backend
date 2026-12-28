package com.algotrade.marketdata.candles;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Map;

/**
 * When each exchange trades, and so where candles start: intraday candles count from the session's open (NSE
 * 09:15, so 30-minute candles are 09:15, 09:45, ...; MCX and currencies 09:00), and a day candle starts at midnight
 * in the exchange's zone. A price from before the open or after the close belongs to no candle.
 */
public final class Sessions {

	/** A session's hours. @param close null: not known, so nothing is after it */
	public record Hours(LocalTime open, LocalTime close) {}

	private static final LocalTime DEFAULT_OPEN = LocalTime.of(9, 15);
	/** Prices move before the open too (the pre-open auction). */
	private static final Duration BEFORE_OPEN = Duration.ofMinutes(15);

	private final Map<String, LocalTime> open;
	private final Map<String, LocalTime> close;
	private final Map<LocalDate, Hours> special;
	private final ZoneId zone;

	public Sessions(Map<String, LocalTime> open, ZoneId zone) {
		this(open, Map.of(), Map.of(), zone);
	}

	/** @param special days with hours of their own on every exchange, such as Muhurat trading */
	public Sessions(Map<String, LocalTime> open, Map<String, LocalTime> close, Map<LocalDate, Hours> special, ZoneId zone) {
		this.open = Map.copyOf(open);
		this.close = Map.copyOf(close);
		this.special = Map.copyOf(special);
		this.zone = zone;
	}

	public ZoneId zone() {
		return zone;
	}

	/** The start of the candle {@code at} falls in; null outside the session. */
	public Instant bucket(String exchange, Interval interval, Instant at) {
		ZonedDateTime local = at.atZone(zone);
		LocalDate day = local.toLocalDate();
		if (interval.isDay()) {
			return day.atStartOfDay(zone).toInstant();
		}
		Hours hours = hours(exchange, day);
		LocalTime time = local.toLocalTime();
		if (time.isBefore(hours.open()) || hours.close() != null && !time.isBefore(hours.close())) {
			return null;
		}
		ZonedDateTime sessionOpen = day.atTime(hours.open()).atZone(zone);
		long minutes = Duration.between(sessionOpen, local).toMinutes();
		return sessionOpen.plusMinutes(Math.floorDiv(minutes, interval.minutes()) * interval.minutes()).toInstant();
	}

	/** Whether prices of {@code exchange} can move now: its session, and the auction before it. */
	public boolean moving(String exchange, Instant at) {
		ZonedDateTime local = at.atZone(zone);
		LocalDate day = local.toLocalDate();
		if (!special.containsKey(day) && (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY)) {
			return false;
		}
		Hours hours = hours(exchange, day);
		return !local.toLocalTime().isBefore(hours.open().minus(BEFORE_OPEN))
				&& (hours.close() == null || local.toLocalTime().isBefore(hours.close()));
	}

	private Hours hours(String exchange, LocalDate day) {
		Hours own = special.get(day);
		return own != null ? own : new Hours(open.getOrDefault(exchange, DEFAULT_OPEN), close.get(exchange));
	}
}
