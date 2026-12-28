package com.algotrade.marketdata.candles;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;

/** What brokers get wrong in their candles never reaches a chart. */
class CandleCheckTest {

	static final Sessions SESSIONS = new Sessions(Map.of("NSE", LocalTime.of(9, 15), "MCX", LocalTime.of(9, 0)),
			Map.of("NSE", LocalTime.of(15, 40)),
			Map.of(LocalDate.of(2027, 10, 29), new Sessions.Hours(LocalTime.of(18, 15), LocalTime.of(19, 15))), TestClock.IST);
	final CandleCheck check = new CandleCheck(SESSIONS);

	static Candle candle(String local, String open, String high, String low, String close, long volume) {
		return new Candle(at(local), price(open), price(high), price(low), price(close), volume, null);
	}

	static BigDecimal price(String p) {
		return p == null ? null : new BigDecimal(p);
	}

	static long at(String local) {
		return TestClock.ist(local).getEpochSecond();
	}

	private List<Candle> check(Candle... raw) {
		return check.check("NSE", Interval.FIVE_MINUTE, List.of(raw), "NSE:INFY");
	}

	@Test
	void aCandleWithoutAPriceIsMissingAndNeverASpikeToZero() {
		assertThat(check(candle("2026-12-23T09:15:00", "100", "101", "99", "100", 5), candle("2026-12-23T09:20:00", "100", "101", "0", "100", 5),
				candle("2026-12-23T09:25:00", null, "101", "99", "100", 5), candle("2026-12-23T09:30:00", "100", "101", "-1", "100", 5)))
				.extracting(Candle::time).containsExactly(at("2026-12-23T09:15:00"));
	}

	@Test
	void theHighAndLowSpanTheOpenAndClose() {
		Candle c = check(candle("2026-12-23T09:15:00", "100", "101", "99", "103", 5)).getFirst();
		assertThat(c.high()).isEqualByComparingTo("103");
		assertThat(c.low()).isEqualByComparingTo("99");
	}

	@Test
	void twoCandlesOfOneTimeAreOneAndAllComeInOrder() {
		List<Candle> checked = check(candle("2026-12-23T09:20:00", "102", "103", "101", "102", 7),
				candle("2026-12-23T09:15:00", "100", "101", "99", "100", 5), candle("2026-12-23T09:15:00", "100", "104", "99", "102", 9));
		assertThat(checked).extracting(Candle::time).containsExactly(at("2026-12-23T09:15:00"), at("2026-12-23T09:20:00"));
		assertThat(checked.getFirst().high()).isEqualByComparingTo("104");
		assertThat(checked.getFirst().close()).isEqualByComparingTo("102");
	}

	@Test
	void nothingOutsideTheSessionMakesACandle() {
		assertThat(check(candle("2026-12-23T09:07:00", "100", "101", "99", "100", 5), candle("2026-12-23T15:35:00", "100", "101", "99", "100", 5),
				candle("2026-12-23T15:40:00", "100", "101", "99", "100", 5), candle("2026-12-23T16:00:00", "100", "101", "99", "100", 5)))
				.extracting(Candle::time).containsExactly(at("2026-12-23T15:35:00"));
	}

	@Test
	void aDayWithOtherHoursHasItsOwnCandles() {
		assertThat(check(candle("2027-10-29T10:00:00", "100", "101", "99", "100", 5), candle("2027-10-29T18:20:00", "100", "101", "99", "100", 5)))
				.extracting(Candle::time).containsExactly(at("2027-10-29T18:20:00"));
		assertThat(SESSIONS.moving("NSE", TestClock.ist("2027-10-29T10:00:00"))).isFalse();
		assertThat(SESSIONS.moving("NSE", TestClock.ist("2027-10-29T18:05:00"))).isTrue();
	}

	@Test
	void pricesMoveFromTheOpeningAuctionToTheCloseOnWeekdays() {
		assertThat(SESSIONS.moving("NSE", TestClock.ist("2026-12-23T08:59:00"))).isFalse();
		assertThat(SESSIONS.moving("NSE", TestClock.ist("2026-12-23T09:01:00"))).isTrue();
		assertThat(SESSIONS.moving("NSE", TestClock.ist("2026-12-23T15:40:00"))).isFalse();
		assertThat(SESSIONS.moving("MCX", TestClock.ist("2026-12-23T23:30:00"))).isTrue(); // no close known: open
		assertThat(SESSIONS.moving("NSE", TestClock.ist("2026-12-26T10:00:00"))).isFalse(); // Saturday
	}
}
