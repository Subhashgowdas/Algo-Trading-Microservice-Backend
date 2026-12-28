package com.algotrade.orderservice.config;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.hours.*}: when each exchange takes orders, in {@code app.trading.zone}.
 *
 * @param opens          exchange to the time it opens; one left out keeps its default
 * @param closes         exchange to the time it stops for the day; one left out keeps its default
 * @param holidays       weekdays without trading, from the exchanges' yearly list
 * @param openOnHolidays exchanges with holidays of their own: the list above does not close them
 * @param special        days with other hours on every exchange, such as Muhurat trading
 */
@ConfigurationProperties("app.trading.hours")
public record MarketHoursProperties(Map<String, LocalTime> opens, Map<String, LocalTime> closes,
		@DefaultValue Set<LocalDate> holidays, @DefaultValue("MCX") Set<String> openOnHolidays,
		@DefaultValue List<Special> special) {

	/** One day's own hours. */
	public record Special(LocalDate day, LocalTime open, LocalTime close) {}

	private static final LocalTime NINE = LocalTime.of(9, 0);
	private static final LocalTime QUARTER_PAST_NINE = LocalTime.of(9, 15);
	/** Shares take orders from the pre-open auction (09:00) to the closing auction (15:40). */
	private static final Map<String, LocalTime> DEFAULT_OPENS = Map.of("NSE", NINE, "BSE", NINE, "NFO", QUARTER_PAST_NINE,
			"BFO", QUARTER_PAST_NINE, "MCX", NINE, "CDS", NINE, "BCD", NINE);
	private static final Map<String, LocalTime> DEFAULT_CLOSES = Map.of("NSE", LocalTime.of(15, 40), "BSE",
			LocalTime.of(15, 40), "NFO", LocalTime.of(15, 45), "BFO", LocalTime.of(15, 45), "MCX", LocalTime.of(23, 55),
			"CDS", LocalTime.of(17, 0), "BCD", LocalTime.of(17, 0));

	public MarketHoursProperties {
		opens = over(DEFAULT_OPENS, opens);
		closes = over(DEFAULT_CLOSES, closes);
		holidays = Set.copyOf(holidays);
		openOnHolidays = Set.copyOf(openOnHolidays);
		special = List.copyOf(special);
	}

	private static Map<String, LocalTime> over(Map<String, LocalTime> defaults, Map<String, LocalTime> set) {
		Map<String, LocalTime> all = new HashMap<>(defaults);
		if (set != null) {
			all.putAll(set);
		}
		return Map.copyOf(all);
	}

	public static MarketHoursProperties defaults() {
		return new MarketHoursProperties(null, null, Set.of(), Set.of("MCX"), List.of());
	}
}
