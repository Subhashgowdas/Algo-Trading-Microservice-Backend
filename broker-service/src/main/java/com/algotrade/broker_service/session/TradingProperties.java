package com.algotrade.broker_service.session;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The trading calendar ({@code app.trading} in application.yaml). Times are local exchange time.
 *
 * @param zone               exchange time zone (Asia/Kolkata)
 * @param days               weekdays the exchanges trade
 * @param holidays           exchange holidays, yyyy-MM-dd; update every year from the NSE holiday list
 * @param instrumentsRefresh when the brokers publish the day's instrument list
 * @param markets            trading hours per market (e.g. NSE, MCX)
 */
@ConfigurationProperties("app.trading")
public record TradingProperties(String zone, List<DayOfWeek> days, List<String> holidays,
		String instrumentsRefresh, Map<String, Market> markets) {

	/**
	 * @param open           first minute of trading, HH:mm
	 * @param close          last minute of trading, HH:mm
	 * @param usWinterClose  close while the US is on winter time (MCX trades until 23:55 then); empty if none
	 */
	public record Market(String open, String close, String usWinterClose) {

		public LocalTime openTime() {
			return LocalTime.parse(open);
		}

		public LocalTime closeTime(boolean usWinter) {
			return usWinter && usWinterClose != null && !usWinterClose.isBlank()
					? LocalTime.parse(usWinterClose) : LocalTime.parse(close);
		}
	}

	public TradingProperties {
		zone = zone == null || zone.isBlank() ? "Asia/Kolkata" : zone;
		days = days == null || days.isEmpty()
				? List.copyOf(EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)) : List.copyOf(days);
		holidays = holidays == null ? List.of() : List.copyOf(holidays);
		instrumentsRefresh = instrumentsRefresh == null || instrumentsRefresh.isBlank() ? "08:30" : instrumentsRefresh;
		markets = markets == null || markets.isEmpty()
				? Map.of("NSE", new Market("09:15", "15:30", null))
				: new TreeMap<>(markets);
		// Fail at startup, not on the first request, if a value cannot be read.
		ZoneId.of(zone);
		LocalTime.parse(instrumentsRefresh);
		holidays.forEach(LocalDate::parse);
		markets.values().forEach(m -> {
			m.openTime();
			m.closeTime(true);
			m.closeTime(false);
		});
	}

	public ZoneId zoneId() {
		return ZoneId.of(zone);
	}

	public Set<LocalDate> holidayDates() {
		return Set.copyOf(holidays.stream().map(LocalDate::parse).toList());
	}
}
