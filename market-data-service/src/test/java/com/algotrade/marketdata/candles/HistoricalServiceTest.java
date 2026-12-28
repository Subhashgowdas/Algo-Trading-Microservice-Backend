package com.algotrade.marketdata.candles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.RequestBudget;
import com.algotrade.marketdata.broker.RequestBudget.Limits;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.kite.KiteCandles;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

/** Closed days fetched once and kept; today from Kite with the live ticks folded in. */
class HistoricalServiceTest {

	static final JsonMapper JSON = JsonMapper.builder().build();

	final TestClock clock = new TestClock("2026-12-23T10:02:30");
	final KiteHttp http = mock(KiteHttp.class);
	final InstrumentIndex index = mock(InstrumentIndex.class);
	final MemoryStore store = new MemoryStore();
	final Sessions sessions = new Sessions(Map.of("NSE", LocalTime.of(9, 15)), TestClock.IST);
	final LiveCandles live = new LiveCandles(sessions, t -> "NSE", clock);
	final TickBook book = new TickBook();
	final Subscriptions subs = new Subscriptions(Duration.ofSeconds(30), clock);
	final BrokerAccess kite = new BrokerAccess(KiteFeed.BROKER, true, u -> Optional.of(new BrokerSession("k", "t")));
	HistoricalService history;
	final Instrument infy = Csv.snapshot().byName().get("NSE:INFY");
	final Instrument fut = Csv.snapshot().byName().get("NFO:NIFTY26DECFUT");

	@BeforeEach
	void setUp() {
		history = new HistoricalService(KiteFeed.BROKER, new KiteCandles(kite, http,
				new RequestBudget("Kite", Duration.ofSeconds(1), 1, clock), Limits.perSecond(100)), index, store,
				new CandleCheck(sessions), live, book, subs, new MarketDataProperties.History(Duration.ofSeconds(30), 3,
						Duration.ofSeconds(5), Duration.ofHours(6), Duration.ofDays(7), Map.of(), Map.of(), List.of()), clock);
		when(index.require(anyLong(), eq("NSE:INFY"))).thenReturn(infy);
		when(index.require(anyLong(), eq("NFO:NIFTY26DECFUT"))).thenReturn(fut);
		when(http.historical(any(), anyLong(), anyString(), anyString(), anyString(), anyBoolean(), anyBoolean()))
				.thenAnswer(inv -> candles(inv.getArgument(2), inv.getArgument(3), inv.getArgument(4)));
	}

	@Test
	void closedDaysAreFetchedOnceAndThenReadFromTheStore() {
		var first = history.candles(1, "NSE:INFY", Interval.DAY, day("2026-12-15"), null, false);
		assertThat(first.candles()).extracting(Candle::time).containsExactly(
				epoch("2026-12-15T00:00"), epoch("2026-12-16T00:00"), epoch("2026-12-17T00:00"), epoch("2026-12-18T00:00"),
				epoch("2026-12-21T00:00"), epoch("2026-12-22T00:00"), epoch("2026-12-23T00:00"));
		history.candles(1, "NSE:INFY", Interval.DAY, day("2026-12-15"), null, false);
		// once for the closed days, once for today (reused for today-for)
		verify(http, times(2)).historical(any(), anyLong(), anyString(), anyString(), anyString(), anyBoolean(), anyBoolean());
		assertThat(store.days).contains(LocalDate.of(2026, 12, 19), LocalDate.of(2026, 12, 20)); // the weekend, too
	}

	@Test
	void aCommoditysCandlesAreItsContractsUnderItsOwnName() {
		when(index.require(anyLong(), eq("MCX:CRUDEOIL"))).thenReturn(Csv.snapshot().byName().get("MCX:CRUDEOIL"));
		when(index.require(anyLong(), eq("MCX:CRUDEOIL27JANFUT"))).thenReturn(Csv.snapshot().byName().get("MCX:CRUDEOIL27JANFUT"));

		var read = history.candles(1, "MCX:CRUDEOIL", Interval.DAY, day("2026-12-21"), null, false);
		assertThat(read.instrument()).isEqualTo("MCX:CRUDEOIL");
		assertThat(read.candles()).hasSize(3);

		history.candles(1, "MCX:CRUDEOIL27JANFUT", Interval.DAY, day("2026-12-21"), null, false);
		verify(http, times(2)).historical(any(), eq(30000001L), anyString(), anyString(), anyString(), anyBoolean(), anyBoolean());
	}

	@Test
	void aLongRangeIsAskedInKitesLargestPieces() {
		history.candles(1, "NSE:INFY", Interval.MINUTE, day("2026-10-01"), null, false);
		ArgumentCaptor<String> from = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
		verify(http, times(3)).historical(any(), eq(408065L), eq("minute"), from.capture(), to.capture(), eq(false), eq(false));
		assertThat(from.getAllValues()).containsExactly("2026-10-01 00:00:00", "2026-11-30 00:00:00", "2026-12-23 00:00:00");
		assertThat(to.getAllValues()).containsExactly("2026-11-29 23:59:59", "2026-12-22 23:59:59", "2026-12-23 10:02:30");
	}

	@Test
	void tooLongARangeIsRefused() {
		assertThatThrownBy(() -> history.candles(1, "NSE:INFY", Interval.MINUTE, day("2026-01-01"), null, false))
				.isInstanceOf(MarketDataException.class).hasMessageContaining("At most 180 days of minute candles");
		assertThatThrownBy(() -> history.candles(1, "NSE:INFY", Interval.MINUTE, day("2026-12-24"), null, false))
				.hasMessageContaining("before now");
		assertThatThrownBy(() -> history.candles(1, "NSE:INFY", Interval.DAY, day("2026-12-01"), null, true))
				.hasMessageContaining("continuous is for futures only");
		history.candles(1, "NFO:NIFTY26DECFUT", Interval.DAY, day("2026-12-22"), day("2026-12-23"), true);
		verify(http).historical(any(), eq(12345601L), eq("day"), anyString(), anyString(), eq(true), eq(true));
	}

	@Test
	void todaysLastCandleMovesWithTheTicksAndReadingTodayStreamsIt() {
		// Kite has 09:15..10:00 in 5-minute candles; ticks arrive for 10:00..10:02
		var before = history.candles(1, "NSE:INFY", Interval.FIVE_MINUTE, day("2026-12-23"), null, false);
		assertThat(before.live()).isFalse();
		assertThat(subs.desired().get(1L)).containsEntry(408065L, Mode.QUOTE);
		live.accept(tick("2026-12-23T10:00:30", "110", 5_000L));
		live.accept(tick("2026-12-23T10:01:30", "120", 5_400L));
		live.accept(tick("2026-12-23T10:02:10", "95", 5_500L));
		var after = history.candles(1, "NSE:INFY", Interval.FIVE_MINUTE, day("2026-12-23"), null, false);
		assertThat(after.live()).isTrue();
		Candle last = after.candles().getLast();
		assertThat(last.time()).isEqualTo(epoch("2026-12-23T10:00"));
		assertThat(last.open()).isEqualByComparingTo("100"); // Kite's open
		assertThat(last.high()).isEqualByComparingTo("120");
		assertThat(last.low()).isEqualByComparingTo("95");
		assertThat(last.close()).isEqualByComparingTo("95");
	}

	@Test
	void aFinishedCandleIsTheBrokersOwnAndOursStandsInWhereThereIsNone() {
		live.accept(tick("2026-12-23T09:56:30", "250", 5_000L)); // a stray price, not in the broker's candle
		var read = history.candles(1, "NSE:INFY", Interval.FIVE_MINUTE, day("2026-12-23"), null, false);
		Candle finished = read.candles().stream().filter(c -> c.time() == epoch("2026-12-23T09:55")).findFirst().orElseThrow();
		assertThat(finished.high()).isEqualByComparingTo("105");
		live.accept(tick("2026-12-23T10:05:10", "120", 5_400L)); // the broker has none of 10:05 yet
		clock.set("2026-12-23T10:05:20");
		assertThat(history.candles(1, "NSE:INFY", Interval.FIVE_MINUTE, day("2026-12-23"), null, false).candles().getLast().open())
				.isEqualByComparingTo("120");
	}

	@Test
	void todaysDayCandleIsTheTicksDayPrices() {
		book.put(new Tick(408065, new BigDecimal("1530"), null, null, 99_999L, null, null, new BigDecimal("1500"),
				new BigDecimal("1540"), new BigDecimal("1490"), new BigDecimal("1495"), null, null, null, null, null, null,
				null, Mode.QUOTE, Tick.STREAM, clock.instant()));
		var read = history.candles(1, "NSE:INFY", Interval.DAY, day("2026-12-23"), null, false);
		Candle today = read.candles().getLast();
		assertThat(today.time()).isEqualTo(epoch("2026-12-23T00:00"));
		assertThat(today.close()).isEqualByComparingTo("1530");
		assertThat(today.high()).isEqualByComparingTo("1540");
		assertThat(today.volume()).isEqualTo(99_999L);
	}

	// ---------------------------------------------------------------- fakes

	/** Kite's answer: a candle per weekday in [from, to] (day), or today's 5-minute candles 09:15 to 10:00. */
	static JsonNode candles(String interval, String from, String to) {
		LocalDateTime f = LocalDateTime.parse(from.replace(' ', 'T'));
		LocalDateTime t = LocalDateTime.parse(to.replace(' ', 'T'));
		StringBuilder rows = new StringBuilder();
		for (LocalDate d = f.toLocalDate(); !d.isAfter(t.toLocalDate()); d = d.plusDays(1)) {
			if (d.getDayOfWeek().getValue() >= 6) {
				continue;
			}
			if ("day".equals(interval)) {
				add(rows, d + "T00:00:00+0530");
			} else {
				for (LocalTime m = LocalTime.of(9, 15); m.isBefore(LocalTime.of(10, 5)); m = m.plusMinutes(5)) {
					add(rows, d + "T" + m + ":00+0530");
				}
			}
		}
		return JSON.readTree("{\"candles\":[" + rows + "]}");
	}

	private static void add(StringBuilder rows, String time) {
		if (!rows.isEmpty()) {
			rows.append(',');
		}
		rows.append("[\"").append(time).append("\",100,105,99,101,1000]");
	}

	private static LocalDateTime day(String d) {
		return LocalDate.parse(d).atStartOfDay();
	}

	private static long epoch(String local) {
		return LocalDateTime.parse(local).atZone(ZoneId.of("Asia/Kolkata")).toEpochSecond();
	}

	private Tick tick(String at, String price, long volume) {
		Instant t = TestClock.ist(at);
		return new Tick(408065, new BigDecimal(price), null, null, volume, null, null, null, null, null, null, null, null,
				null, null, t, null, null, Mode.FULL, Tick.STREAM, t);
	}

	/** The store, in memory. */
	static final class MemoryStore extends CandleStore {
		final TreeMap<Long, Candle> candles = new TreeMap<>();
		final Set<LocalDate> days = new HashSet<>();

		MemoryStore() {
			super(null, null, new TestClock("2026-12-23T10:00:00"));
		}

		@Override
		public Set<LocalDate> cachedDays(String broker, String instrument, Interval interval, boolean continuous,
				LocalDate from, LocalDate to) {
			Set<LocalDate> out = new HashSet<>();
			days.stream().filter(d -> !d.isBefore(from) && !d.isAfter(to)).forEach(out::add);
			return out;
		}

		@Override
		public void save(String broker, String instrument, long token, Interval interval, boolean continuous,
				List<Candle> list, LocalDate firstDay, LocalDate lastDay, Instant at) {
			list.forEach(c -> candles.put(c.time(), c));
			firstDay.datesUntil(lastDay.plusDays(1)).forEach(days::add);
		}

		@Override
		public List<Candle> read(String broker, String instrument, Interval interval, boolean continuous, Instant from,
				Instant to) {
			return new ArrayList<>(candles.subMap(from.getEpochSecond(), true, to.getEpochSecond(), false).values());
		}
	}
}
