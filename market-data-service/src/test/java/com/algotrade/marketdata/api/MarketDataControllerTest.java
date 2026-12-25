package com.algotrade.marketdata.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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

import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.instruments.InstrumentList;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.kite.MarketDataException.Reason;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.marketdata.ticker.KiteTicker;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.brokersession.BrokerSession;

/** Who may read market data, what each answer looks like, and how refusals read, behind the real security chain. */
@WebMvcTest(controllers = MarketDataController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class, QuoteReader.class })
class MarketDataControllerTest {

	@Autowired private MockMvc mockMvc;
	@MockitoBean private KiteAccess kite;
	@MockitoBean private InstrumentIndex index;
	@MockitoBean private Quotes quotes;
	@MockitoBean private HistoricalService history;
	@MockitoBean private OptionChainService chains;
	@MockitoBean private StreamHub hub;
	@MockitoBean private KiteTicker ticker;

	final InstrumentList snapshot = Csv.snapshot();

	@BeforeEach
	void setUp() {
		when(kite.enabled()).thenReturn(true);
		when(index.ensure(anyLong())).thenReturn(snapshot);
	}

	@Test
	void marketDataNeedsAValidTokenForThisServiceWithBrokerRead() throws Exception {
		mockMvc.perform(get("/api/market-data/status")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/market-data/status").header("Authorization", Tokens.bearer("broker:read", "order-service")))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/market-data/status").header("Authorization", Tokens.bearer("profile")))
				.andExpect(status().isForbidden());
		when(kite.find(7)).thenReturn(Optional.of(new BrokerSession("k", "t")));
		mockMvc.perform(get("/api/market-data/status").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.broker").value("ZERODHA"))
				.andExpect(jsonPath("$.enabled").value(true))
				.andExpect(jsonPath("$.loggedIn").value(true));
	}

	@Test
	void quotesComeInTheOrderAskedAndUnknownNamesAreListedAsMissing() throws Exception {
		Instant at = Instant.parse("2026-12-23T04:30:00Z");
		when(quotes.read(eq(7L), any(), eq(Mode.QUOTE))).thenReturn(Map.of(408065L,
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
	void anotherBrokersAccountIsNeverAnsweredWithZerodhasData() throws Exception {
		mockMvc.perform(get("/api/market-data/quotes?i=NSE:INFY&broker=FYERS").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		mockMvc.perform(get("/api/market-data/option-chain?underlying=NIFTY&broker=PAPER").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(status().isOk());
	}

	@Test
	void candlesAreCompactArraysAndADateAsToIncludesThatDay() throws Exception {
		when(history.candles(eq(7L), eq("NSE:INFY"), eq(Interval.FIVE_MINUTE), eq(LocalDateTime.parse("2026-12-01T00:00")),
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
		when(chains.chain(eq(7L), isNull(), eq("NIFTY"), isNull(), isNull()))
				.thenThrow(new MarketDataException(Reason.NOT_LOGGED_IN, "Log in to Zerodha today to see its market data."));
		mockMvc.perform(get("/api/market-data/option-chain?underlying=NIFTY").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BROKER_LOGIN_NEEDED"));
		when(chains.expiries(eq(7L), anyString(), anyString()))
				.thenThrow(new MarketDataException(Reason.OFF, "off"));
		mockMvc.perform(get("/api/market-data/option-chain/expiries?exchange=NFO&underlying=NIFTY")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("ZERODHA_DATA_OFF"));
		when(history.candles(anyLong(), anyString(), any(), any(), any(), anyBoolean()))
				.thenThrow(new MarketDataException(Reason.RATE_LIMITED, "slow down"));
		mockMvc.perform(get("/api/market-data/candles?i=NSE:INFY&interval=day&from=2026-12-01")
				.header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isTooManyRequests())
				.andExpect(jsonPath("$.code").value("BROKER_RATE_LIMITED"));
	}

	@Test
	void optionChainListsAreAnswered() throws Exception {
		when(chains.underlyings(7, "NFO")).thenReturn(List.of("BANKNIFTY", "NIFTY"));
		when(chains.expiries(7, "NFO", "NIFTY")).thenReturn(List.of(LocalDate.of(2026, 12, 31)));
		mockMvc.perform(get("/api/market-data/option-chain/underlyings?exchange=NFO").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(jsonPath("$[1]").value("NIFTY"));
		mockMvc.perform(get("/api/market-data/option-chain/expiries?exchange=NFO&underlying=NIFTY").header("Authorization",
				Tokens.bearer("broker:read"))).andExpect(jsonPath("$[0]").value("2026-12-31"));
		verify(chains).expiries(7, "NFO", "NIFTY");
	}
}
