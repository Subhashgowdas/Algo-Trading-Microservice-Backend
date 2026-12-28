package com.algotrade.marketdata.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.DailyFigures;
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.reference.ReferenceLists;
import com.algotrade.marketdata.reference.ReferenceLists.Group;
import com.algotrade.marketdata.reference.References;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** The shares of an index with what their day and their year look like. */
class MarketScanTest {

	private static final long INFY = 408065;

	final TestClock clock = new TestClock("2026-12-24T11:00:00");
	final Quotes quotes = mock(Quotes.class);
	final HistoricalService history = mock(HistoricalService.class);
	final List<Runnable> queued = new ArrayList<>();
	final MarketDataProperties.Market settings = new MarketDataProperties.Market("IT", Duration.ofSeconds(15), 2, "", Duration.ofMinutes(30));
	final ReferenceLists lists = new ReferenceLists(clock.instant(), Set.of(), Map.of("INFY", "Information Technology"),
			List.of(new Group("IT", "Nifty IT", Set.of("INFY", "UNLISTED")), new Group("BANK", "Nifty Bank", Set.of())));
	final MarketScan scan = scan(lists);

	private MarketScan scan(ReferenceLists known) {
		return new MarketScan(Csv.index(clock), References.loaded(known, clock), quotes,
				new DailyFigures<>(history, YearFigures.DAYS, days -> YearFigures.of(days, settings.averageDays()), queued::add, clock),
				settings, clock);
	}

	@BeforeEach
	void setUp() {
		trades("1530", "1540", "1490", "1500");
		when(history.candles(anyLong(), eq("NSE:INFY"), eq(Interval.DAY), any(), any(), eq(false))).thenReturn(new Candles("ZERODHA",
				"NSE:INFY", "day", false, List.of(day("1900", "1400", 9_000), day("1600", "1450", 100), day("1550", "1480", 300)), false));
	}

	private void trades(String last, String high, String low, String close) {
		when(quotes.read(anyLong(), any(), eq(Mode.QUOTE), any())).thenReturn(Map.of(INFY, new Tick(INFY, new BigDecimal(last), null,
				new BigDecimal("1520.5"), 1000L, null, null, null, new BigDecimal(high), new BigDecimal(low), new BigDecimal(close),
				clock.instant(), null, null, null, clock.instant(), null, null, Mode.QUOTE, Tick.REST, clock.instant())));
	}

	private static Candle day(String high, String low, long volume) {
		return new Candle(0, BigDecimal.ONE, new BigDecimal(high), new BigDecimal(low), BigDecimal.ONE, volume, null);
	}

	@Test
	void aShareHasItsDayAtOnceAndItsYearWhenThatIsRead() {
		MarketScan.View first = scan.view(7, null);
		assertThat(first.group()).isEqualTo("IT");
		assertThat(first.groups()).extracting(MarketScan.GroupView::name).containsExactly("Nifty IT", "Nifty Bank");
		assertThat(first.complete()).isFalse();
		assertThat(first.rows()).as("a member the broker does not list is left out").singleElement().satisfies(row -> {
			assertThat(row.sector()).isEqualTo("Information Technology");
			assertThat(row.change()).isEqualByComparingTo("30");
			assertThat(row.changePercent()).isEqualByComparingTo("2.00");
			assertThat(row.value()).isEqualByComparingTo("1520500");
			assertThat(row.averageVolume()).isNull();
		});

		queued.forEach(Runnable::run);
		clock.advance(Duration.ofSeconds(16));
		MarketScan.View second = scan.view(7, "IT");
		assertThat(second.complete()).isTrue();
		assertThat(second.rows().getFirst().averageVolume()).as("of the last two days").isEqualTo(200);
		assertThat(second.rows().getFirst().yearHigh()).isEqualByComparingTo("1900");
		assertThat(second.rows().getFirst().yearLow()).isEqualByComparingTo("1400");
	}

	@Test
	void todayCountsForTheYear() {
		trades("1950", "1960", "0", "1500");
		scan.view(7, null);
		queued.forEach(Runnable::run);
		clock.advance(Duration.ofSeconds(16));
		assertThat(scan.view(7, null).rows().getFirst().yearHigh()).isEqualByComparingTo("1960");
		assertThat(scan.view(7, null).rows().getFirst().yearLow()).as("no low yet is not a low of 0").isEqualByComparingTo("1400");
	}

	@Test
	void aScanIsSharedForAWhile() {
		scan.view(7, null);
		scan.view(8, "IT");
		verify(quotes, times(1)).read(anyLong(), any(), any(), any());
		clock.advance(Duration.ofSeconds(16));
		scan.view(8, null);
		verify(quotes, times(2)).read(anyLong(), any(), any(), any());
	}

	@Test
	void anUnknownListAndListsNotLoadedYetAreSaid() {
		assertThatThrownBy(() -> scan.view(7, "NOPE")).isInstanceOf(MarketDataException.class).hasMessageContaining("NOPE");
		assertThatThrownBy(() -> scan(ReferenceLists.NONE).view(7, null)).isInstanceOf(MarketDataException.class)
				.hasMessageContaining("being loaded");
	}
}
