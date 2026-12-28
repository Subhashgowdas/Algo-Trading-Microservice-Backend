package com.algotrade.marketdata.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.feed.BrokerFeed;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.feed.TestFeeds;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.OptionHistory;
import com.algotrade.marketdata.options.OptionScan;
import com.algotrade.marketdata.options.Underlyings;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.brokersession.BrokerSession;

/** Who may read market data, what each answer looks like, and how refusals read, behind the real security chain. */
@WebMvcTest(controllers = MarketDataController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class })
class MarketDataControllerTest {

	@Autowired private MockMvc mockMvc;
	@MockitoBean private BrokerFeeds feeds;
	final QuoteSnapshot quotes = mock(QuoteSnapshot.class);
	final BrokerFeed zerodha = TestFeeds.zerodha().quotes(quotes).feed();

	@BeforeEach
	void setUp() {
		TestFeeds.answer(feeds, zerodha);
		when(zerodha.instruments().ensure(anyLong())).thenReturn(Csv.snapshot());
	}

	@Test
	void marketDataNeedsAValidTokenForThisServiceWithBrokerRead() throws Exception {
		mockMvc.perform(get("/api/market-data/status")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/market-data/status").header("Authorization", Tokens.bearer("broker:read", "order-service")))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/market-data/status").header("Authorization", Tokens.bearer("profile")))
				.andExpect(status().isForbidden());
		when(zerodha.access().find(7)).thenReturn(Optional.of(new BrokerSession("k", "t")));
		mockMvc.perform(get("/api/market-data/status").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.broker").value("ZERODHA"))
				.andExpect(jsonPath("$.enabled").value(true))
				.andExpect(jsonPath("$.loggedIn").value(true));
	}

	@Test
	void quotesComeInTheOrderAskedAndUnknownNamesAreListedAsMissing() throws Exception {
		Instant at = Instant.parse("2026-12-23T04:30:00Z");
		when(quotes.read(eq(7L), any(), eq(Mode.QUOTE), eq(Use.READ))).thenReturn(Map.of(408065L,
				new Tick(408065, new BigDecimal("1523.45"), null, null, 10L, null, null, null, null, null,
						new BigDecimal("1500"), null, null, null, null, at, null, null, Mode.QUOTE, Tick.STREAM, at)));
		mockMvc.perform(get("/api/market-data/quotes?i=nse:infy,NSE:NOPE").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.quotes[0].instrument").value("NSE:INFY"))
				.andExpect(jsonPath("$.quotes[0].lastPrice").value(1523.45))
				.andExpect(jsonPath("$.quotes[0].change").value(23.45))
				.andExpect(jsonPath("$.quotes[0].changePercent").value(1.56))
				.andExpect(jsonPath("$.quotes[0].oi").doesNotExist()) // a stock has no open interest
				.andExpect(jsonPath("$.quotes[0].source").value("STREAM"))
				.andExpect(jsonPath("$.missing[0]").value("NSE:NOPE"));
	}

	@Test
	void anAccountIsAnsweredWithItsOwnBrokersDataAndPaperWithTheLoginThereIs() throws Exception {
		BrokerFeed fyers = TestFeeds.fyers(true).feed();
		TestFeeds.answer(feeds, zerodha, fyers);
		String chain = "/api/market-data/option-chain?underlying=NIFTY&broker=";
		mockMvc.perform(get(chain + "FYERS").header("Authorization", Tokens.bearer("broker:read"))).andExpect(status().isOk());
		verify(fyers.chains()).chain(7, null, "NIFTY", null, null);
		verify(zerodha.chains(), never()).chain(anyLong(), any(), any(), any(), any());

		mockMvc.perform(get(chain + "UPSTOX").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

		mockMvc.perform(get(chain + "PAPER").header("Authorization", Tokens.bearer("broker:read"))).andExpect(status().isOk());
		verify(zerodha.chains()).chain(7, null, "NIFTY", null, null); // logged in to neither: the first of the order
		when(fyers.access().find(7)).thenReturn(Optional.of(new BrokerSession("k", "t")));
		mockMvc.perform(get(chain + "PAPER").header("Authorization", Tokens.bearer("broker:read"))).andExpect(status().isOk());
		verify(fyers.chains(), times(2)).chain(7, null, "NIFTY", null, null);
	}

	@Test
	void candlesAreCompactArraysAndADateAsToIncludesThatDay() throws Exception {
		when(zerodha.candles().candles(eq(7L), eq("NSE:INFY"), eq(Interval.FIVE_MINUTE), eq(LocalDateTime.parse("2026-12-01T00:00")),
				eq(LocalDateTime.parse("2026-12-03T00:00")), eq(false))).thenReturn(new Candles("ZERODHA",
						"NSE:INFY", "5minute", false, List.of(new Candle(1_766_000_000L, new BigDecimal("1500"),
								new BigDecimal("1510"), new BigDecimal("1495"), new BigDecimal("1505"), 1234, null)), false));
		mockMvc.perform(get("/api/market-data/candles?i=NSE:INFY&interval=5minute&from=2026-12-01&to=2026-12-02")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.interval").value("5minute"))
				.andExpect(jsonPath("$.candles[0][0]").value(1_766_000_000L))
				.andExpect(jsonPath("$.candles[0][1]").value(1500))
				.andExpect(jsonPath("$.candles[0][5]").value(1234));
		mockMvc.perform(get("/api/market-data/candles?i=NSE:INFY&interval=2minute&from=2026-12-01")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/market-data/candles?i=NSE:INFY&interval=day&from=yesterday")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.detail").value("from is a date (2026-12-01) or a date and time (2026-12-01T09:15)."));
	}

	@Test
	void refusalsHaveTheirOwnCodes() throws Exception {
		when(zerodha.chains().chain(eq(7L), isNull(), eq("NIFTY"), isNull(), isNull()))
				.thenThrow(new MarketDataException(Reason.NOT_LOGGED_IN, "Log in to Zerodha today to see its market data."));
		mockMvc.perform(get("/api/market-data/option-chain?underlying=NIFTY").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BROKER_LOGIN_NEEDED"));
		when(zerodha.chains().expiries(eq(7L), anyString(), anyString()))
				.thenThrow(new MarketDataException(Reason.OFF, "off"));
		mockMvc.perform(get("/api/market-data/option-chain/expiries?exchange=NFO&underlying=NIFTY")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("MARKET_DATA_OFF"));
		when(zerodha.candles().candles(anyLong(), anyString(), any(), any(), any(), anyBoolean()))
				.thenThrow(new MarketDataException(Reason.RATE_LIMITED, "slow down"));
		mockMvc.perform(get("/api/market-data/candles?i=NSE:INFY&interval=day&from=2026-12-01")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("BROKER_RATE_LIMITED"));
	}

	@Test
	void optionChainListsAreAnswered() throws Exception {
		when(zerodha.underlyings().list(7, null)).thenReturn(List.of(
				new Underlyings.Underlying("NFO", "NIFTY", Underlyings.Kind.INDEX, "NSE:NIFTY 50"),
				new Underlyings.Underlying("MCX", "CRUDEOIL", Underlyings.Kind.COMMODITY, null)));
		when(zerodha.chains().expiries(7, "NFO", "NIFTY")).thenReturn(List.of(LocalDate.of(2026, 12, 31)));
		mockMvc.perform(get("/api/market-data/option-chain/underlyings").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(jsonPath("$[0].spot").value("NSE:NIFTY 50"))
				.andExpect(jsonPath("$[1].kind").value("COMMODITY"));
		mockMvc.perform(get("/api/market-data/option-chain/expiries?exchange=NFO&underlying=NIFTY").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(jsonPath("$[0]").value("2026-12-31"));
		verify(zerodha.chains()).expiries(7, "NFO", "NIFTY");
	}

	@Test
	void theHistoryOfAChainAndTheScanAreAnsweredWhileTheyAreStillRead() throws Exception {
		LocalDate expiry = LocalDate.of(2026, 12, 31);
		OptionChainService.Window window = new OptionChainService.Window("NFO", "NIFTY", expiry, null, List.of(), null, 15);
		when(zerodha.chains().window(7, "NFO", "NIFTY", null, (Integer) null)).thenReturn(window);
		when(zerodha.chainHistory().of(7, window)).thenReturn(
				new OptionHistory.View("NFO", "NIFTY", expiry, null, null, true, 3, 41, null));
		when(zerodha.optionScan().view(7)).thenReturn(new OptionScan.View(Instant.parse("2026-12-23T04:30:00Z"), List.of()));
		mockMvc.perform(get("/api/market-data/option-chain/history?exchange=NFO&underlying=NIFTY").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(jsonPath("$.loading").value(true)).andExpect(jsonPath("$.read").value(3));
		mockMvc.perform(get("/api/market-data/option-scan").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(jsonPath("$.rows").isEmpty());
		mockMvc.perform(get("/api/market-data/option-scan").header("Authorization", Tokens.bearer("profile")))
				.andExpect(status().isForbidden());
	}
}
