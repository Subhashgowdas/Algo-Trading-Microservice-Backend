package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.CandleHistory;

/** A chain's last session put together from the candles of its contracts, read in the background. */
class OptionHistoryTest {

	static final LocalDate EXPIRY = LocalDate.of(2026, 12, 31);
	static final double VOL = 0.14;

	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	final Map<String, List<Candle>> candles = new HashMap<>();
	final List<String> asked = new ArrayList<>();
	final List<Runnable> queued = new ArrayList<>();
	final CandleHistory source = (long userId, String name, Interval interval, LocalDateTime from, LocalDateTime to,
			boolean continuous) -> {
		asked.add(name);
		return new Candles("ZERODHA", name, interval.wire(), continuous, candles.getOrDefault(name, List.of()), false);
	};
	final MarketDataProperties.Options settings = new MarketDataProperties.Options(0.065, 15, 50,
			Map.of("NIFTY", "NSE:NIFTY 50"), Map.of(), Map.of(), Duration.ofMinutes(3), Duration.ofMinutes(1));
	final OptionHistory history = new OptionHistory(source, settings, queued::add, clock);
	final OptionChainService.Window window = window();

	static OptionChainService.Window window() {
		List<Instrument> rows = Csv.rows();
		return new OptionChainService.Window("NFO", "NIFTY", EXPIRY,
				rows.stream().filter(i -> i.instrument().equals("NSE:NIFTY 50")).findFirst().orElseThrow(),
				rows.stream().filter(i -> i.isOption() && EXPIRY.equals(i.expiry()) && "NIFTY".equals(i.name())).toList(),
				new BigDecimal("24100"), 2);
	}

	static long time(String local) {
		return LocalDateTime.parse(local).atZone(TestClock.IST).toEpochSecond();
	}

	static Candle candle(String local, double close, Long oi) {
		BigDecimal c = BigDecimal.valueOf(close);
		return new Candle(time(local), c, c, c, c, 0, oi);
	}

	void runQueued() {
		List<Runnable> now = new ArrayList<>(queued);
		queued.clear();
		now.forEach(Runnable::run);
	}

	@Test
	void theFirstAnswerIsHowFarItIsAndThenTheWholeSession() {
		candles.put("NSE:NIFTY 50", List.of(candle("2026-12-22T15:25:00", 24000, null),
				candle("2026-12-23T09:15:00", 24110, null), candle("2026-12-23T09:20:00", 24190, null)));
		double t = Black76.years(LocalDateTime.parse("2026-12-23T09:20:00").atZone(TestClock.IST).toInstant(),
				settings.expiresAt("NFO", "NIFTY", EXPIRY, TestClock.IST));
		double call = Black76.price(true, 24130, 24100, t, 0.065, VOL);
		double put = Black76.price(false, 24130, 24100, t, 0.065, VOL);
		candles.put("NFO:NIFTY26D3124100CE", List.of(candle("2026-12-23T09:15:00", call, 1000L)));
		candles.put("NFO:NIFTY26D3124100PE", List.of(candle("2026-12-23T09:15:00", put, 3000L)));
		candles.put("NFO:NIFTY26D3124200PE", List.of(candle("2026-12-23T09:20:00", 150, 1000L)));

		OptionHistory.View first = history.of(7, window);
		assertThat(first.loading()).isTrue();
		assertThat(first.series()).isNull();
		assertThat(first.of()).isEqualTo(11);
		history.of(7, window);
		assertThat(queued).hasSize(1); // one reading, however often it is asked
		runQueued();

		OptionHistory.View view = history.of(7, window);
		assertThat(view.loading()).isFalse();
		assertThat(view.problem()).isNull();
		OptionHistory.Series s = view.series();
		assertThat(s.day()).isEqualTo(LocalDate.of(2026, 12, 23)); // the day before is left out
		assertThat(s.times()).containsExactly(time("2026-12-23T09:15:00"), time("2026-12-23T09:20:00"));
		assertThat(s.callOi()).containsExactly(1000L, 1000L);
		assertThat(s.putOi()).containsExactly(3000L, 4000L);
		assertThat(s.pcr()).containsExactly(3.0, 4.0);
		assertThat(s.atmIv().getFirst()).isCloseTo(VOL * 100, within(0.1));
		assertThat(s.atmIv().get(1)).isNull(); // 24200 is at the money then, and its call has not traded
		assertThat(s.straddle().getFirst().doubleValue()).isCloseTo(call + put, within(0.01));
		assertThat(s.strikes()).extracting(OptionHistory.StrikeOi::strike).extracting(BigDecimal::intValue)
				.containsExactly(23900, 24000, 24100, 24200, 24300);
		assertThat(s.strikes().get(3).putOi()).containsExactly(null, 1000L);
		assertThat(asked).hasSize(11).startsWith("NSE:NIFTY 50");
		assertThat(queued).isEmpty();
	}

	@Test
	void anOldAnswerStaysWhileItIsReadAgain() {
		candles.put("NSE:NIFTY 50", List.of(candle("2026-12-23T09:15:00", 24110, null)));
		history.of(7, window);
		runQueued();
		clock.advance(Duration.ofMinutes(4));
		OptionHistory.View again = history.of(7, window);
		assertThat(again.loading()).isTrue();
		assertThat(again.series()).isNotNull();
	}

	@Test
	void aFailureIsToldAndTriedAgainAfterAWhile() {
		OptionHistory broken = new OptionHistory((userId, name, interval, from, to, continuous) -> {
			throw new MarketDataException(MarketDataException.Reason.NOT_LOGGED_IN, "Log in to Zerodha.");
		}, settings, queued::add, clock);
		broken.of(7, window);
		runQueued();
		assertThat(broken.of(7, window).problem()).isEqualTo("Log in to Zerodha.");
		assertThat(queued).isEmpty();
		clock.advance(OptionHistory.RETRY_AFTER.plusSeconds(1));
		assertThat(broken.of(7, window).loading()).isTrue();
	}
}
