package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.config.MarketHoursProperties;
import com.algotrade.orderservice.config.MarketHoursProperties.Special;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.MarketSession;

class MarketHoursTest {

	private final MarketHours hours = new MarketHours(new MarketHoursProperties(null, null,
			Set.of(LocalDate.of(2027, 3, 26), LocalDate.of(2027, 10, 29)), Set.of("MCX"),
			List.of(new Special(LocalDate.of(2027, 10, 29), LocalTime.of(18, 15), LocalTime.of(19, 15)))),
			new TradingProperties(ZoneId.of("Asia/Kolkata")));

	private static Instant ist(String at) {
		return OffsetDateTime.parse(at + ":00+05:30").toInstant();
	}

	private MarketSession at(String instrument, String at) {
		return hours.session(instrument, false, ist(at)).orElseThrow();
	}

	@Test
	void eachExchangeHasItsOwnHours() {
		assertThat(at("NSE:INFY", "2026-12-28T09:05")).isEqualTo(new MarketSession(true, ist("2026-12-28T15:40"), false));
		assertThat(at("NFO:NIFTY26DEC24000CE", "2026-12-28T09:05"))
				.isEqualTo(new MarketSession(false, ist("2026-12-28T09:15"), false));
		assertThat(hours.isOpen("MCX:GOLD27FEBFUT", ist("2026-12-28T22:00"))).isTrue();
		assertThat(hours.isOpen("NSE:INFY", ist("2026-12-28T15:40"))).isFalse();
	}

	@Test
	void aWeekendAndAHolidayLeadToTheNextTradingDay() {
		assertThat(at("NSE:INFY", "2026-12-27T11:00").changeAt()).isEqualTo(ist("2026-12-28T09:00"));
		// Good Friday, then the weekend; the commodity exchange has holidays of its own
		assertThat(at("NSE:INFY", "2027-03-26T11:00")).isEqualTo(new MarketSession(false, ist("2027-03-29T09:00"), false));
		assertThat(hours.isOpen("MCX:GOLD27APRFUT", ist("2027-03-26T18:00"))).isTrue();
	}

	@Test
	void aSpecialSessionHasItsOwnHoursEvenOnAHoliday() {
		assertThat(hours.isOpen("NSE:INFY", ist("2027-10-29T11:00"))).isFalse();
		assertThat(at("NSE:INFY", "2027-10-29T18:30")).isEqualTo(new MarketSession(true, ist("2027-10-29T19:15"), false));
	}

	@Test
	void anUnknownExchangeHasNoSession() {
		assertThat(hours.session("NOPE:X", false, ist("2026-12-28T11:00"))).isEmpty();
	}
}
