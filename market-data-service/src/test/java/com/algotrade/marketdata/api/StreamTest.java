package com.algotrade.marketdata.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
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
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.LiveCandles;
import com.algotrade.marketdata.candles.Sessions;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.instruments.InstrumentList;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.marketdata.ticker.KiteTicker;
import com.algotrade.marketdata.ticker.Quotes;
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
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class, StreamTest.Hub.class, QuoteReader.class })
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
		StreamHub streamHub(Quotes quotes, TickBook book, KiteTicker ticker, Subscriptions subscriptions,
				OptionChainService chains, LiveCandles live) {
			return new StreamHub(quotes, book, ticker, subscriptions, chains, live, new MarketDataProperties.Stream(
					Duration.ofMillis(250), Duration.ofSeconds(1), Duration.ofSeconds(30), Duration.ofSeconds(10),
					Duration.ofSeconds(15), 3, 1, Duration.ofMinutes(1)), CLOCK);
		}
	}

	@Autowired private MockMvc mockMvc;
	@Autowired private StreamHub hub;
	@Autowired private TickBook book;
	@Autowired private Subscriptions subscriptions;
	@MockitoBean private KiteAccess kite;
	@MockitoBean private InstrumentIndex index;
	@MockitoBean private Quotes quotes;
	@MockitoBean private HistoricalService history;
	@MockitoBean private OptionChainService chains;
	@MockitoBean private KiteTicker ticker;

	final InstrumentList snapshot = Csv.snapshot();

	@BeforeEach
	void setUp() {
		when(index.require(anyLong(), eq("NSE:INFY"))).thenReturn(snapshot.byName().get("NSE:INFY"));
		when(index.require(anyLong(), eq("NSE:NIFTY 50"))).thenReturn(snapshot.byName().get("NSE:NIFTY 50"));
		when(quotes.read(eq(7L), any(), eq(Mode.QUOTE))).thenAnswer(inv -> {
			Tick t = tick(408065, "1500");
			book.put(t);
			return Map.of(408065L, t);
		});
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
	void aStreamTakesALimitedNumberOfInstrumentsAndIntradayCandlesOnly() throws Exception {
		mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY&candles=day").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/market-data/stream?i=NSE:INFY,NSE:INFY").header("Authorization", Tokens.bearer("profile")))
				.andExpect(status().isForbidden());
	}

	private static Tick tick(long token, String price) {
		return new Tick(token, new BigDecimal(price), null, null, null, null, null, null, null, null, null, null, null, null,
				null, CLOCK.instant(), null, null, Mode.QUOTE, Tick.STREAM, CLOCK.instant());
	}

	private static void await(Supplier<Boolean> condition) throws InterruptedException {
		for (int i = 0; i < 100 && !condition.get(); i++) {
			Thread.sleep(20);
		}
		assertThat(condition.get()).as("in time").isTrue();
	}
}
