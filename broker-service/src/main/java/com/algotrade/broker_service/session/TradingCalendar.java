package com.algotrade.broker_service.session;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

import org.springframework.stereotype.Component;

/**
 * Is a market open (trading days, holidays, hours). Built from {@link TradingProperties}.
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

	public TradingCalendar(TradingProperties properties) {
		this.properties = properties;
		this.zone = properties.zoneId();
		this.days = Set.copyOf(properties.days());
		this.holidays = properties.holidayDates();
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

}
