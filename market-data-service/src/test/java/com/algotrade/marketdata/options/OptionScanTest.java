package com.algotrade.marketdata.options;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.options.OptionScan.BuildUp;
import com.algotrade.marketdata.options.OptionScan.Row;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** Each underlying on its near-month future and the options that expire with it. */
class OptionScanTest {

	final TestClock clock = new TestClock("2026-12-31T10:00:00"); // the December future is gone: January is near
	final InstrumentIndex index = Csv.index(clock);
	final Quotes quotes = mock(Quotes.class);
	final PreviousOi previousOi = mock(PreviousOi.class);
	final IvDays ivDays = mock(IvDays.class);
	final MarketDataProperties.Options settings = new MarketDataProperties.Options(0.065, 15, 50,
			Map.of("NIFTY", "NSE:NIFTY 50"), Map.of(), Map.of(), Duration.ofMinutes(3), Duration.ofMinutes(1));
	final OptionScan scan = new OptionScan(index, new Underlyings(index, settings), quotes, previousOi, ivDays, settings,
			() -> List.of(7L), clock);
	final Map<String, Tick> ticks = new HashMap<>();

	@BeforeEach
	void setUp() {
		tick("NSE:NIFTY 50", "24010", "24110", null);
		tick("NFO:NIFTY27JANFUT", "24100", "24200", 110_000L);
		tick("NFO:NIFTY27JAN24000CE", "400", "420", 1000L);
		tick("NFO:NIFTY27JAN24000PE", "320", "300", 1000L);
		when(quotes.read(anyLong(), any(), any(), any())).thenAnswer(inv -> {
			Map<Long, Tick> out = new HashMap<>();
			for (Instrument i : inv.<Collection<Instrument>>getArgument(1)) {
				if (ticks.containsKey(i.instrument())) {
					out.put(i.token(), ticks.get(i.instrument()));
				}
			}
			return out;
		});
		when(previousOi.of(anyLong(), any())).thenReturn(Map.of("NFO:NIFTY27JANFUT", 100_000L));
		when(ivDays.before(any())).thenReturn(Map.of("NIFTY", Collections.nCopies(IvDays.ENOUGH_DAYS, 1.0)));
	}

	void tick(String name, String last, String close, Long oi) {
		long token = Csv.rows().stream().filter(i -> i.instrument().equals(name)).findFirst().orElseThrow().token();
		ticks.put(name, new Tick(token, new BigDecimal(last), null, null, 0L, null, null, null, null, null,
				new BigDecimal(close), clock.instant(), oi, null, null, clock.instant(), List.of(), List.of(), Mode.FULL, "test",
				clock.instant()));
	}

	@Test
	void anUnderlyingIsReadOnItsNearMonth() {
		Row row = scan.view(7).rows().getFirst();
		assertThat(row.underlying()).isEqualTo("NIFTY");
		assertThat(row.change()).isEqualByComparingTo("-100");
		assertThat(row.changePercent()).isEqualByComparingTo("-0.41");
		assertThat(row.expiry()).isEqualTo(LocalDate.of(2027, 1, 26));
		assertThat(row.impliedMove()).isCloseTo(720 / 24010.0 * 100, within(0.01));
		assertThat(row.atmIv()).isBetween(10.0, 20.0);
		assertThat(row.ivPercentile()).isEqualTo(100);
		assertThat(row.oiChange()).isEqualTo(10.0);
		assertThat(row.buildUp()).isEqualTo(BuildUp.SHORT_BUILD_UP); // the price fell, new positions were opened
		verify(ivDays).save(eq(LocalDate.of(2026, 12, 31)), argThat(m -> m.get("NIFTY").equals(row.atmIv())));
	}

	@Test
	void theScanIsReadOnceAMinuteForEveryone() {
		scan.view(7);
		scan.view(8);
		verify(quotes, times(2)).read(anyLong(), any(), any(), any());
		clock.advance(Duration.ofSeconds(61));
		scan.view(8);
		verify(quotes, times(4)).read(anyLong(), any(), any(), any());
	}

	@Test
	void aPriceOfAnotherDayIsNotKeptAsTodays() {
		Tick old = ticks.get("NSE:NIFTY 50");
		ticks.put("NSE:NIFTY 50", new Tick(old.token(), old.lastPrice(), null, null, 0L, null, null, null, null, null,
				old.close(), Instant.parse("2026-12-30T10:00:00Z"), null, null, null, Instant.parse("2026-12-30T10:00:00Z"),
				List.of(), List.of(), Mode.FULL, "test", clock.instant()));
		scan.keepDay();
		verify(ivDays).save(any(), eq(Map.of()));
		verify(ivDays, never()).save(any(), argThat(m -> !m.isEmpty()));
	}

	@Test
	void priceAndOpenInterestTogetherNameTheBuildUp() {
		assertThat(BuildUp.of(1, 5)).isEqualTo(BuildUp.LONG_BUILD_UP);
		assertThat(BuildUp.of(1, -5)).isEqualTo(BuildUp.SHORT_COVERING);
		assertThat(BuildUp.of(-1, 5)).isEqualTo(BuildUp.SHORT_BUILD_UP);
		assertThat(BuildUp.of(-1, -5)).isEqualTo(BuildUp.LONG_UNWINDING);
		assertThat(BuildUp.of(0, 5)).isNull();
	}

	@Test
	void aPercentileNeedsEnoughDays() {
		assertThat(IvDays.percentile(15.0, Collections.nCopies(IvDays.ENOUGH_DAYS - 1, 1.0))).isNull();
		assertThat(IvDays.percentile(null, Collections.nCopies(100, 1.0))).isNull();
	}
}
