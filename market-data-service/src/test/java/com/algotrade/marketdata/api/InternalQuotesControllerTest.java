package com.algotrade.marketdata.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.marketdata.feed.BrokerFeed;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.feed.TestFeeds;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.internal.InternalApiAutoConfiguration;
import com.algotrade.security.internal.InternalHeaders;

/** order-service's prices: the service key instead of a user token, the user named in the request. */
@WebMvcTest(controllers = InternalQuotesController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE,
		"app.internal.api-key=" + InternalQuotesControllerTest.KEY })
@ImportAutoConfiguration({ AlgoTradeSecurityAutoConfiguration.class, InternalApiAutoConfiguration.class })
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class })
class InternalQuotesControllerTest {

	static final String KEY = "internal-key-for-tests-0123456789abcdef";

	@Autowired private MockMvc mockMvc;
	@MockitoBean private BrokerFeeds feeds;
	final QuoteSnapshot quotes = mock(QuoteSnapshot.class);

	@BeforeEach
	void setUp() {
		BrokerFeed zerodha = TestFeeds.zerodha().quotes(quotes).feed();
		TestFeeds.answer(feeds, zerodha);
		when(zerodha.instruments().ensure(anyLong())).thenReturn(Csv.snapshot());
	}

	@Test
	void theServiceKeyIsRequired() throws Exception {
		mockMvc.perform(get("/internal/v1/quotes?userId=7&i=NSE:INFY")).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("INTERNAL_KEY_INVALID"));
		mockMvc.perform(get("/internal/v1/quotes?userId=7&i=NSE:INFY").header(InternalHeaders.INTERNAL_KEY, "wrong"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(get("/internal/v1/quotes?userId=7&i=NSE:INFY").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isUnauthorized()); // a user token is not a service key
		verify(quotes, never()).read(anyLong(), any(), any(), any());
	}

	@Test
	void theUserNamedIsReadWithTheirOwnLogin() throws Exception {
		Instant at = Instant.parse("2026-12-23T04:30:00Z");
		when(quotes.read(eq(7L), any(), eq(Mode.QUOTE), eq(Use.RELIED_ON))).thenReturn(Map.of(408065L,
				new Tick(408065, new BigDecimal("1523.45"), null, null, 10L, null, null, null, null, null,
						new BigDecimal("1500"), null, null, null, null, at, null, null, Mode.QUOTE, Tick.STREAM, at)));

		mockMvc.perform(get("/internal/v1/quotes?userId=7&i=NSE:INFY&i=NSE:NOPE&mode=quote").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.quotes[0].instrument").value("NSE:INFY"))
				.andExpect(jsonPath("$.quotes[0].lastPrice").value(1523.45))
				.andExpect(jsonPath("$.quotes[0].close").value(1500))
				.andExpect(jsonPath("$.missing[0]").value("NSE:NOPE"));
		verify(quotes).read(eq(7L), any(), eq(Mode.QUOTE), eq(Use.RELIED_ON));
	}
}
