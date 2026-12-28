package com.algotrade.marketdata.candles;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** Today's candles from ticks: aligned like Kite's, volume from the day's traded volume. */
class LiveCandlesTest {

	static final long INFY = 408065;
	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final Sessions sessions = new Sessions(Map.of("NSE", LocalTime.of(9, 15), "MCX", LocalTime.of(9, 0)), TestClock.IST);
	final LiveCandles live = new LiveCandles(sessions, token -> token == INFY ? "NSE" : null, clock);

	@Test
	void candlesStartAtTheSessionOpenLikeKites() {
		assertThat(bucket("NSE", Interval.THIRTY_MINUTE, "2026-12-23T09:50:10")).isEqualTo(TestClock.ist("2026-12-23T09:45:00"));
		assertThat(bucket("NSE", Interval.TEN_MINUTE, "2026-12-23T09:24:59")).isEqualTo(TestClock.ist("2026-12-23T09:15:00"));
		assertThat(bucket("NSE", Interval.SIXTY_MINUTE, "2026-12-23T15:29:00")).isEqualTo(TestClock.ist("2026-12-23T15:15:00"));
		assertThat(bucket("MCX", Interval.SIXTY_MINUTE, "2026-12-23T23:10:00")).isEqualTo(TestClock.ist("2026-12-23T23:00:00"));
		assertThat(bucket("NSE", Interval.DAY, "2026-12-23T14:00:00")).isEqualTo(TestClock.ist("2026-12-23T00:00:00"));
		assertThat(bucket("NSE", Interval.MINUTE, "2026-12-23T09:07:00")).isNull(); // pre-open
	}

	@Test
	void ticksMakeMinuteCandlesWithTheVolumeTradedInEach() {
		tick("2026-12-23T09:30:05", "1500", 10_000L);
		tick("2026-12-23T09:30:20", "1504", 10_400L);
		tick("2026-12-23T09:30:50", "1498", 10_500L);
		tick("2026-12-23T09:31:10", "1501", 10_900L);
		List<Candle> minutes = live.candles(INFY, "NSE", Interval.MINUTE);
		assertThat(minutes).hasSize(2);
		Candle first = minutes.getFirst();
		assertThat(first.time()).isEqualTo(TestClock.ist("2026-12-23T09:30:00").getEpochSecond());
		assertThat(first.open()).isEqualByComparingTo("1500");
		assertThat(first.high()).isEqualByComparingTo("1504");
		assertThat(first.low()).isEqualByComparingTo("1498");
		assertThat(first.close()).isEqualByComparingTo("1498");
		assertThat(first.volume()).isEqualTo(500); // the first tick is the baseline
		assertThat(minutes.getLast().volume()).isEqualTo(400);
	}

	@Test
	void longerIntervalsFoldTheMinutes() {
		tick("2026-12-23T09:44:30", "100", 1_000L);
		tick("2026-12-23T09:45:10", "101", 1_100L);
		tick("2026-12-23T09:52:00", "99", 1_300L);
		tick("2026-12-23T09:59:59", "102", 1_350L);
		tick("2026-12-23T10:00:01", "103", 1_400L);
		List<Candle> fifteen = live.candles(INFY, "NSE", Interval.FIFTEEN_MINUTE);
		assertThat(fifteen).extracting(Candle::time).containsExactly(
				TestClock.ist("2026-12-23T09:30:00").getEpochSecond(), TestClock.ist("2026-12-23T09:45:00").getEpochSecond(),
				TestClock.ist("2026-12-23T10:00:00").getEpochSecond());
		Candle mid = fifteen.get(1);
		assertThat(mid.open()).isEqualByComparingTo("101");
		assertThat(mid.high()).isEqualByComparingTo("102");
		assertThat(mid.low()).isEqualByComparingTo("99");
		assertThat(mid.close()).isEqualByComparingTo("102");
		assertThat(mid.volume()).isEqualTo(350);
		assertThat(live.since(INFY, "NSE", Interval.FIFTEEN_MINUTE, null)).singleElement().extracting(Candle::close)
				.isEqualTo(new BigDecimal("103"));
	}

	@Test
	void aNewDayStartsAfreshAndOldDaysAreDropped() {
		tick("2026-12-23T15:20:00", "100", 5_000L);
		clock.set("2026-12-24T09:20:00");
		assertThat(live.candles(INFY, "NSE", Interval.MINUTE)).isEmpty(); // yesterday's are not today's
		tick("2026-12-24T09:20:00", "105", 100L);
		assertThat(live.candles(INFY, "NSE", Interval.MINUTE)).singleElement().extracting(Candle::open)
				.isEqualTo(new BigDecimal("105"));
		clock.set("2026-12-25T10:00:00");
		live.evictOldDays();
		assertThat(live.since(INFY, "NSE", Interval.MINUTE, null)).isEmpty();
	}

	@Test
	void ticksWithoutAPriceOrOfAnUnlistedInstrumentAreIgnored() {
		live.accept(tickOf(INFY, null, 10L, "2026-12-23T09:30:00"));
		live.accept(tickOf(999, "10", 10L, "2026-12-23T09:30:00"));
		assertThat(live.candles(INFY, "NSE", Interval.MINUTE)).isEmpty();
		assertThat(live.candles(999, "NSE", Interval.MINUTE)).isEmpty();
	}

	private Instant bucket(String exchange, Interval interval, String at) {
		return sessions.bucket(exchange, interval, TestClock.ist(at));
	}

	private void tick(String at, String price, Long volume) {
		live.accept(tickOf(INFY, price, volume, at));
	}

	static Tick tickOf(long token, String price, Long volume, String at) {
		Instant t = TestClock.ist(at);
		return new Tick(token, price == null ? null : new BigDecimal(price), null, null, volume, null, null, null, null,
				null, null, null, null, null, null, t, null, null, Mode.FULL, Tick.STREAM, t);
	}
}
