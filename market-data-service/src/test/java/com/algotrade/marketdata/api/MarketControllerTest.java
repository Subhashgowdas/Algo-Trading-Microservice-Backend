package com.algotrade.marketdata.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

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
import com.algotrade.marketdata.market.MarketScan;
import com.algotrade.marketdata.market.ParticipantPositions;
import com.algotrade.marketdata.market.Participants;
import com.algotrade.marketdata.market.Participants.Side;
import com.algotrade.marketdata.market.Participants.Who;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;

@WebMvcTest(controllers = MarketController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE })
@ImportAutoConfiguration(AlgoTradeSecurityAutoConfiguration.class)
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class })
class MarketControllerTest {

	@Autowired private MockMvc mvc;
	@MockitoBean private BrokerFeeds feeds;
	@MockitoBean private ParticipantPositions participants;

	@Test
	void theScanIsForWhoMaySeeMarketData() throws Exception {
		BrokerFeed zerodha = TestFeeds.zerodha().feed();
		TestFeeds.answer(feeds, zerodha);
		when(zerodha.marketScan().view(7, "IT")).thenReturn(new MarketScan.View(Instant.EPOCH, "IT", List.of(), true, List.of()));
		mvc.perform(get("/api/market-data/market-scan?group=IT").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(status().isOk()).andExpect(jsonPath("$.group").value("IT"));
		mvc.perform(get("/api/market-data/market-scan").header("Authorization", Tokens.bearer("profile"))).andExpect(status().isForbidden());
	}

	@Test
	void positionsByParticipantAreNamed() throws Exception {
		Side side = new Side(3, 1);
		when(participants.latest()).thenReturn(List.of(new Participants(LocalDate.of(2026, 12, 24),
				List.of(new Participants.Row(Who.FII, side, side, side, side)))));
		mvc.perform(get("/api/market-data/participants").header("Authorization", Tokens.bearer("broker:read")))
				.andExpect(jsonPath("$[0].date").value("2026-12-24")).andExpect(jsonPath("$[0].rows[0].who").value("FII"))
				.andExpect(jsonPath("$[0].rows[0].indexFutures.bought").value(3));
	}
}
