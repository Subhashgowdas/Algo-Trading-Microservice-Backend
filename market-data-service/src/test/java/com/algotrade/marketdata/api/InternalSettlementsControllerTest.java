package com.algotrade.marketdata.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.feed.TestFeeds;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.options.ExpirySettlements.Close;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.internal.InternalApiAutoConfiguration;
import com.algotrade.security.internal.InternalHeaders;

/** order-service's settlement prices: the service key, the user named in the request. */
@WebMvcTest(controllers = InternalSettlementsController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE,
		"app.internal.api-key=" + InternalQuotesControllerTest.KEY })
@ImportAutoConfiguration({ AlgoTradeSecurityAutoConfiguration.class, InternalApiAutoConfiguration.class })
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class })
class InternalSettlementsControllerTest {

	static final String URL = "/internal/v1/settlement-prices?userId=7&instrument=NSE:NIFTY 50&day=2026-12-29";
	static final LocalDate DAY = LocalDate.parse("2026-12-29");

	@Autowired private MockMvc mockMvc;
	@MockitoBean private BrokerFeeds feeds;
	final ExpirySettlements settlements = mock(ExpirySettlements.class);

	@BeforeEach
	void setUp() {
		TestFeeds.answer(feeds, TestFeeds.zerodha().settlements(settlements).feed());
	}

	@Test
	void theServiceKeyIsRequired() throws Exception {
		mockMvc.perform(get(URL)).andExpect(status().isUnauthorized());
		mockMvc.perform(get(URL).header("Authorization", Tokens.bearer("broker:read"))).andExpect(status().isUnauthorized());
		verify(settlements, never()).close(anyLong(), anyString(), any());
	}

	@Test
	void theVerifiedCloseForTheUserNamed() throws Exception {
		when(settlements.close(7, "NSE:NIFTY 50", DAY)).thenReturn(new Close("NSE:NIFTY 50", DAY,
				new BigDecimal("24187.35"), true, true, "Kite day close of NSE:NIFTY 50 on 2026-12-29", null));

		mockMvc.perform(get(URL).header(InternalHeaders.INTERNAL_KEY, InternalQuotesControllerTest.KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.instrument").value("NSE:NIFTY 50"))
				.andExpect(jsonPath("$.price").value(24187.35))
				.andExpect(jsonPath("$.known").value(true))
				.andExpect(jsonPath("$.verified").value(true))
				.andExpect(jsonPath("$.source").value("Kite day close of NSE:NIFTY 50 on 2026-12-29"));
	}

	@Test
	void anInstrumentWithoutASettlementPriceIsABadRequest() throws Exception {
		when(settlements.close(7, "NSE:NIFTY 50", DAY))
				.thenThrow(MarketDataException.invalid("A settlement price is the close of an NSE or BSE instrument."));

		mockMvc.perform(get(URL).header(InternalHeaders.INTERNAL_KEY, InternalQuotesControllerTest.KEY))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
	}
}
