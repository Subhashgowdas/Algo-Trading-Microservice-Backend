package com.algotrade.broker_service.session;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Is a market open, and when does the "instrument day" start. Built from {@link TradingProperties}.
 * <p>
 * MCX closes at 23:30 IST while the US is on summer time and at 23:55 while it is on winter time
 * (early November to early March); that switch is taken from the America/New_York time-zone rules.
 */
@Component
public class TradingCalendar {

	private static final ZoneId US_EASTERN = ZoneId.of("America/New_York");

	private final TradingProperties properties;
	private final ZoneId zone;
	private final Set<DayOfWeek> days;
	private final Set<LocalDate> holidays;
	private final LocalTime instrumentsRefresh;
	private final Clock clock;

	@Autowired
	public TradingCalendar(TradingProperties properties) {
		this(properties, Clock.systemUTC());
	}

	public TradingCalendar(TradingProperties properties, Clock clock) {
		this.properties = properties;
		this.zone = properties.zoneId();
		this.days = Set.copyOf(properties.days());
		this.holidays = properties.holidayDates();
		this.instrumentsRefresh = LocalTime.parse(properties.instrumentsRefresh());
		this.clock = clock;
	}

	public ZoneId zone() {
		return zone;
	}

	public boolean isTradingDay(LocalDate date) {
		return days.contains(date.getDayOfWeek()) && !holidays.contains(date);
	}

	/** True while at least one configured market is trading. */
	public boolean isAnyMarketOpen(Instant at) {
		return properties.markets().keySet().stream().anyMatch(market -> isOpen(market, at));
	}

	public boolean isAnyMarketOpenNow() {
		return isAnyMarketOpen(clock.instant());
	}

	/** @param market a key of {@code app.trading.markets}, e.g. NSE */
	public boolean isOpen(String market, Instant at) {
		TradingProperties.Market hours = properties.markets().get(market);
		if (hours == null) {
			return false;
		}
		ZonedDateTime local = at.atZone(zone);
		if (!isTradingDay(local.toLocalDate())) {
			return false;
		}
		boolean usWinter = !US_EASTERN.getRules().isDaylightSavings(at);
		LocalTime time = local.toLocalTime();
		return !time.isBefore(hours.openTime()) && time.isBefore(hours.closeTime(usWinter));
	}

	/**
	 * The start of the instrument day {@code at} belongs to: today's refresh time (08:30 IST) once
	 * it has passed, else yesterday's. Brokers publish a new instrument list once a day, so a list
	 * fetched after this instant is current until the next one.
	 */
	public Instant instrumentDayStart(Instant at) {
		ZonedDateTime local = at.atZone(zone);
		ZonedDateTime start = local.toLocalDate().atTime(instrumentsRefresh).atZone(zone);
		return (start.isAfter(local) ? start.minusDays(1) : start).toInstant();
	}

	/** When the next instrument day starts. */
	public Instant nextInstrumentDayStart(Instant at) {
		return instrumentDayStart(at).atZone(zone).plusDays(1).toInstant();
	}
}
