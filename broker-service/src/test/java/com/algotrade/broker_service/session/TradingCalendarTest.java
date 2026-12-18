package com.algotrade.broker_service.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class TradingCalendarTest {

	private final TradingCalendar calendar = new TradingCalendar(new TradingProperties("Asia/Kolkata", null,
			List.of("2026-12-25"), "08:30", Map.of(
					"NSE", new TradingProperties.Market("09:15", "15:30", null),
					"MCX", new TradingProperties.Market("09:00", "23:30", "23:55"))));

	@Test
	void nseHoursOnATradingDay() {
		assertThat(calendar.isOpen("NSE", ist("2026-12-07T09:14:59"))).isFalse(); // Monday
		assertThat(calendar.isOpen("NSE", ist("2026-12-07T09:15:00"))).isTrue();
		assertThat(calendar.isOpen("NSE", ist("2026-12-07T15:29:59"))).isTrue();
		assertThat(calendar.isOpen("NSE", ist("2026-12-07T15:30:00"))).isFalse();
	}

	@Test
	void weekendsAndHolidaysAreClosed() {
		assertThat(calendar.isAnyMarketOpen(ist("2026-12-05T11:00:00"))).isFalse(); // Saturday
		assertThat(calendar.isAnyMarketOpen(ist("2026-12-25T11:00:00"))).isFalse(); // holiday
	}

	@Test
	void mcxTradesLaterWhileTheUsIsOnWinterTime() {
		assertThat(calendar.isOpen("MCX", ist("2026-12-07T23:45:00"))).isTrue(); // December: until 23:55
		assertThat(calendar.isOpen("MCX", ist("2026-07-06T23:45:00"))).isFalse(); // July: until 23:30
	}

	@Test
	void theInstrumentDayStartsAtHalfPastEight() {
		assertThat(calendar.instrumentDayStart(ist("2026-12-07T08:29:00"))).isEqualTo(ist("2026-12-06T08:30:00"));
		assertThat(calendar.instrumentDayStart(ist("2026-12-07T08:30:00"))).isEqualTo(ist("2026-12-07T08:30:00"));
		assertThat(calendar.nextInstrumentDayStart(ist("2026-12-07T10:00:00"))).isEqualTo(ist("2026-12-08T08:30:00"));
	}

	private static Instant ist(String localDateTime) {
		return Instant.parse(localDateTime + "+05:30");
	}
}
