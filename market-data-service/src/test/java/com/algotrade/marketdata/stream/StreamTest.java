package com.algotrade.marketdata.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.api.ApiExceptionHandler;
import com.algotrade.marketdata.api.MarketDataController;
import com.algotrade.marketdata.api.Tokens;
import com.algotrade.marketdata.candles.LiveCandles;
import com.algotrade.marketdata.candles.Sessions;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.feed.BrokerFeed;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.feed.TestFeeds;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.TickStream;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.marketdata.ticker.OrderBooks;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;

/** Live streams as server-sent events: the snapshot, then only what changed, and the limits. */
@WebMvcTest(controllers = MarketDataController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class, StreamTest.Hub.class })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD) // each test starts with no open stream
class StreamTest {

	static final TestClock CLOCK = new TestClock("2026-12-23T10:00:00");

	@TestConfiguration
	static class Hub {
		@Bean
		TickBook tickBook() {
			return new TickBook();
		}

		@Bean
		Subscriptions subscriptions() {
			return new Subscriptions(Duration.ofSeconds(30), CLOCK);
		}

		@Bean
		LiveCandles liveCandles() {
			return new LiveCandles(new Sessions(Map.of("NSE", LocalTime.of(9, 15)), TestClock.IST), t -> "NSE", CLOCK);
		}

		@Bean
		QuoteSnapshot quotes() {
			return mock(QuoteSnapshot.class, CALLS_REAL_METHODS);
		}

		@Bean
		StreamHub streamHub(QuoteSnapshot quotes, TickBook book, Subscriptions subscriptions, LiveCandles live) {
			return new StreamHub(quotes, book, OrderBooks.none(CLOCK), mock(TickStream.class), subscriptions, mock(OptionChainService.class), live,
					new MarketDataProperties.Stream(Duration.ofMillis(250), Duration.ofSeconds(1), Duration.ofSeconds(30),
							Duration.ofSeconds(15), 3, 1, Duration.ofMinutes(1)), CLOCK);
		}
	}

	@Autowired private MockMvc mockMvc;
	@Autowired private StreamHub hub;
	@Autowired private TickBook book;
	@Autowired private Subscriptions subscriptions;
	@Autowired private LiveCandles live;
	@Autowired private QuoteSnapshot quotes;
	@MockitoBean private BrokerFeeds feeds;

	@BeforeEach
	void setUp() {
		BrokerFeed zerodha = TestFeeds.zerodha().quotes(quotes).streams(hub).feed();
		TestFeeds.answer(feeds, zerodha);
		when(zerodha.instruments().ensure(anyLong())).thenReturn(Csv.snapshot());
		doAnswer(inv -> {
			Tick t = tick(408065, "1500");
			book.put(t);
			return Map.of(408065L, t);
		}).when(quotes).read(eq(7L), any(), eq(Mode.QUOTE), any());
	}

	@Test
	void aStreamSendsTheSnapshotThenOnlyWhatChanged() throws Exception {
		MvcResult result = mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY,NSE:NIFTY 50")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(request().asyncStarted()).andReturn();
		Supplier<String> body = () -> {
			try {
				return result.getResponse().getContentAsString();
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		};
		await(() -> body.get().contains("event:snapshot"));
		assertThat(body.get()).contains("\"instrument\":\"NSE:INFY\"").contains("\"lastPrice\":1500");
		assertThat(subscriptions.desired().get(7L)).containsOnlyKeys(408065L, 256265L);

		hub.push();
		Thread.sleep(100);
		assertThat(body.get()).doesNotContain("event:ticks"); // nothing changed since the snapshot

		book.put(tick(256265, "24100.5"));
		hub.push();
		await(() -> body.get().matches("(?s).*event:ticks\ndata:.*NSE:NIFTY 50.*\n\n"));
		String ticks = body.get().substring(body.get().indexOf("event:ticks"));
		assertThat(ticks).contains("NSE:NIFTY 50").doesNotContain("NSE:INFY");
		assertThat(hub.open(7)).isEqualTo(1);

		// one stream per user here: a second is refused until the first ends
		mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("LIMIT_REACHED"));
	}

	@Test
	void anOrderBookOnTheScreenIsStreamedInFullAndACommodityMovesWithItsContract() throws Exception {
		MvcResult result = mockMvc.perform(get("/api/market-data/stream").param("i", "MCX:CRUDEOIL", "MCX:CRUDEOIL27JANFUT")
				.param("depth", "NSE:INFY").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(request().asyncStarted()).andReturn();
		Supplier<String> body = () -> new String(result.getResponse().getContentAsByteArray());
		await(() -> body.get().contains("event:snapshot"));
		assertThat(subscriptions.desired().get(7L)).containsEntry(408065L, Mode.FULL).containsEntry(30000001L, Mode.QUOTE)
				.hasSize(2);
		assertThat(subscriptions.desired().get(7L).keySet().iterator().next()).as("needed most").isEqualTo(408065L);

		book.put(tick(30000001, "6012"));
		hub.push();
		await(() -> body.get().matches("(?s).*event:ticks\ndata:.*\n\n"));
		String ticks = body.get().substring(body.get().indexOf("event:ticks"));
		assertThat(ticks).contains("\"MCX:CRUDEOIL\"").contains("\"MCX:CRUDEOIL27JANFUT\"");
	}

	@Test
	void oneStreamFeedsChartsOfSeveralIntervalsAndFinishesACandleBeforeTheNext() throws Exception {
		MvcResult result = mockMvc.perform(get("/api/market-data/stream").param("i", "NSE:NIFTY 50", "NFO:EXPIRED")
				.param("candles", "NSE:INFY@minute", "NSE:INFY@5minute")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(request().asyncStarted()).andReturn();
		Supplier<String> body = () -> new String(result.getResponse().getContentAsByteArray());
		await(() -> body.get().contains("event:snapshot"));
		assertThat(subscriptions.desired().get(7L)).containsOnlyKeys(408065L, 256265L);

		trade("2026-12-23T10:00:10", "1501");
		hub.push();
		await(() -> body.get().contains("event:candles"));
		assertThat(body.get()).contains("\"interval\":\"minute\"").contains("\"interval\":\"5minute\"");

		// the last trade of the minute and the first of the next arrive between two pushes
		int before = body.get().length();
		trade("2026-12-23T10:00:59", "1505");
		trade("2026-12-23T10:01:00", "1504");
		hub.push();
		await(() -> body.get().substring(before).matches("(?s).*event:candles\ndata:.*\n\n")); // all of it written
		String candles = body.get().substring(body.get().lastIndexOf("event:candles"));
		long minute = TestClock.ist("2026-12-23T10:00:00").getEpochSecond();
		assertThat(candles).contains("[" + minute + ",1501,1505,1501,1505,0,null]")
				.contains("[" + (minute + 60) + ",1504,1504,1504,1504,0,null]")
				.contains("[" + minute + ",1501,1505,1501,1504,0,null]"); // the 5-minute one goes on
	}

	@Test
	void aStreamTakesALimitedNumberOfInstrumentsAndIntradayCandlesOnly() throws Exception {
		mockMvc.perform(get("/api/market-data/stream?i=NFO:EXPIRED").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY&candles=day").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY&candles=NSE:INFY@day").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY,NSE:INFY").header("Authorization", Tokens.bearer("profile")))
				.andExpect(status().isForbidden());
	}

	private static Tick tick(long token, String price) {
		return new Tick(token, new BigDecimal(price), null, null, null, null, null, null, null, null, null, null, null, null,
				null, CLOCK.instant(), null, null, Mode.QUOTE, Tick.STREAM, CLOCK.instant());
	}

	private void trade(String time, String price) {
		Instant at = TestClock.ist(time);
		Tick t = new Tick(408065, new BigDecimal(price), null, null, null, null, null, null, null, null, null, null, null,
				null, null, at, null, null, Mode.QUOTE, Tick.STREAM, at);
		book.put(t);
		live.accept(t);
	}

	private static void await(Supplier<Boolean> condition) throws InterruptedException {
		for (int i = 0; i < 100 && !condition.get(); i++) {
			Thread.sleep(20);
		}
		assertThat(condition.get()).as("in time").isTrue();
	}
}
