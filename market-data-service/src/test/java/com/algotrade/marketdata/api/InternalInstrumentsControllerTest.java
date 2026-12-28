package com.algotrade.marketdata.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.feed.TestFeeds;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.InstrumentKind;
import com.algotrade.marketdata.instruments.InstrumentList;
import com.algotrade.marketdata.instruments.InstrumentSearch;
import com.algotrade.marketdata.instruments.ListState;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.reference.ReferenceIndex;
import com.algotrade.marketdata.reference.ReferenceLists;
import com.algotrade.marketdata.reference.References;
import com.algotrade.marketdata.security.MarketDataSecurityConfig;
import com.algotrade.security.AlgoTradeSecurityAutoConfiguration;
import com.algotrade.security.internal.InternalApiAutoConfiguration;
import com.algotrade.security.internal.InternalHeaders;

/** order-service's instrument list: the service key instead of a user token; nothing waits for a load. */
@WebMvcTest(controllers = InternalInstrumentsController.class, properties = {
		"algotrade.security.jwt.issuer=" + Tokens.ISSUER,
		"algotrade.security.jwt.audience=" + Tokens.AUDIENCE,
		"app.internal.api-key=" + InternalInstrumentsControllerTest.KEY })
@ImportAutoConfiguration({ AlgoTradeSecurityAutoConfiguration.class, InternalApiAutoConfiguration.class })
@Import({ MarketDataSecurityConfig.class, ApiExceptionHandler.class, Tokens.Keys.class,
		InternalInstrumentsControllerTest.Today.class })
class InternalInstrumentsControllerTest {

	static final String KEY = "internal-key-for-tests-0123456789abcdef";
	static final Instant LOADED = Instant.parse("2026-12-23T03:30:00Z");

	@TestConfiguration
	static class Today {
		@Bean
		Clock clock() {
			return Clock.fixed(Instant.parse("2026-12-23T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
		}

		/** One ready-made list, and INFY's sector. */
		@Bean
		ReferenceIndex referenceIndex(Clock clock) {
			ReferenceLists lists = new ReferenceLists(LOADED, java.util.Set.of(),
					java.util.Map.of("INFY", "Information Technology"),
					java.util.List.of(new ReferenceLists.Group("IT", "IT", java.util.Set.of("INFY", "TCS"))));
			return References.loaded(lists, clock);
		}

		/** The real rules; listing an instrument never reads a price. */
		@Bean
		ExpirySettlements expirySettlements(Clock clock) {
			return new ExpirySettlements(KiteFeed.BROKER, (userId, name, interval, from, to, continuous) -> {
				throw new AssertionError("no prices are read for the list");
			}, new MarketDataProperties.Options(0.065, 15, 50, java.util.Map.of("NIFTY", "NSE:NIFTY 50"), java.util.Map.of(), null,
					null, null), clock);
		}
	}

	@Autowired private MockMvc mockMvc;
	@Autowired private Clock clock;
	@Autowired private ReferenceIndex reference;
	@Autowired private ExpirySettlements settlements;
	@MockitoBean private BrokerFeeds feeds;
	final InstrumentCatalog catalog = mock(InstrumentCatalog.class);
	final InstrumentList list = Csv.snapshot();

	@BeforeEach
	void setUp() {
		TestFeeds.answer(feeds, TestFeeds.zerodha().list(catalog, new InstrumentSearch(catalog, reference, clock))
				.settlements(settlements).feed());
		ListState state = new ListState(LOADED, list.count(), true, false, null);
		when(catalog.state()).thenReturn(state);
		when(catalog.state(org.mockito.ArgumentMatchers.anyLong())).thenReturn(state);
		when(catalog.refresh(org.mockito.ArgumentMatchers.anyLong())).thenReturn(state);
		when(catalog.search(org.mockito.ArgumentMatchers.anyLong(), any()))
				.thenAnswer(call -> list.search(call.getArgument(1)));
		when(catalog.listed(any())).thenAnswer(call -> Optional.ofNullable(list.byName().get((String) call.getArgument(0))));
	}

	@Test
	void searchAnswersTheMatchesAndTheListState() throws Exception {
		mockMvc.perform(get("/internal/v1/instruments/search?userId=7&w=infosys&broker=ZERODHA")
				.header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].instrument").value("NSE:INFY"))
				.andExpect(jsonPath("$.items[0].instrumentType").value("EQ"))
				.andExpect(jsonPath("$.items[0].tickSize").value(0.05))
				.andExpect(jsonPath("$.items[0].lotSize").value(1))
				.andExpect(jsonPath("$.items[0].brokerSymbol").value("NSE:INFY"))
				.andExpect(jsonPath("$.items[0].settlement").doesNotExist())
				.andExpect(jsonPath("$.list.brokerCode").value("ZERODHA"))
				.andExpect(jsonPath("$.list.fresh").value(true))
				.andExpect(jsonPath("$.list.count").value(21));
		ArgumentCaptor<InstrumentList.Query> asked = ArgumentCaptor.forClass(InstrumentList.Query.class);
		verify(catalog).search(eq(7L), asked.capture());
		org.assertj.core.api.Assertions.assertThat(asked.getValue().words()).containsExactly("INFOSYS");
		org.assertj.core.api.Assertions.assertThat(asked.getValue().limit()).isEqualTo(20);
	}

	@Test
	void aKindOrAReadyMadeListNarrowsTheSearchAndMayStandAlone() throws Exception {
		mockMvc.perform(get("/internal/v1/instruments/search?userId=7&kind=INDEX&kind=ETF").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items.length()").value(2))
				.andExpect(jsonPath("$.items[0].kind").value(InstrumentKind.INDEX.name()))
				.andExpect(jsonPath("$.items[0].sector").doesNotExist());
		mockMvc.perform(get("/internal/v1/instruments/search?userId=7&group=it").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].instrument").value("NSE:INFY"))
				.andExpect(jsonPath("$.items[0].kind").value("STOCK"))
				.andExpect(jsonPath("$.items[0].sector").value("Information Technology"));
		mockMvc.perform(get("/internal/v1/instruments/groups").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0].code").value("IT"))
				.andExpect(jsonPath("$[0].count").value(2));
		for (String wrong : java.util.List.of("userId=7", "userId=7&kind=CRYPTO", "userId=7&group=%3B")) {
			mockMvc.perform(get("/internal/v1/instruments/search?" + wrong).header(InternalHeaders.INTERNAL_KEY, KEY))
					.andExpect(status().isBadRequest());
		}
		mockMvc.perform(get("/internal/v1/instruments/search?userId=7&group=NOPE").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isNotFound());
	}

	@Test
	void findIsTheListAsItIsWithoutAUserOrStartsALoadWithOne() throws Exception {
		mockMvc.perform(get("/internal/v1/instruments/find?i=nfo:nifty26d3124000ce").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.item.instrument").value("NFO:NIFTY26D3124000CE"))
				.andExpect(jsonPath("$.item.strike").value(24000))
				.andExpect(jsonPath("$.item.lotSize").value(75))
				.andExpect(jsonPath("$.item.expiry").value("2026-12-31"))
				.andExpect(jsonPath("$.item.settlement").value("CASH"))
				.andExpect(jsonPath("$.item.settlementSpot").value("NSE:NIFTY 50"))
				.andExpect(jsonPath("$.list.fresh").value(true));
		verify(catalog, never()).state(org.mockito.ArgumentMatchers.anyLong());
		mockMvc.perform(get("/internal/v1/instruments/find?i=NSE:NOPE&userId=7").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.item").doesNotExist());
		verify(catalog).state(7L);
	}

	@Test
	void statusAndRefreshNameTheUserWhoseLoginLoadsIt() throws Exception {
		mockMvc.perform(get("/internal/v1/instruments/status?userId=7").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk()).andExpect(jsonPath("$.loading").value(false));
		mockMvc.perform(post("/internal/v1/instruments/refresh?userId=7").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isOk());
		verify(catalog).refresh(7L);
	}

	@Test
	void anotherBrokersListOrABadQueryIs400AndNoKeyIs401() throws Exception {
		mockMvc.perform(get("/internal/v1/instruments/status?userId=7&broker=UPSTOX").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/internal/v1/instruments/search?userId=7&w=%25%25").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/internal/v1/instruments/search?userId=7&w=INFY&exchange=N1").header(InternalHeaders.INTERNAL_KEY, KEY))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/internal/v1/instruments/status?userId=7")).andExpect(status().isUnauthorized());
		verify(catalog, never()).search(org.mockito.ArgumentMatchers.anyLong(), any());
	}
}
