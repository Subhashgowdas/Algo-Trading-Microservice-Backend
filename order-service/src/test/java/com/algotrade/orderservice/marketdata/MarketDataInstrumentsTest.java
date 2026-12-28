package com.algotrade.orderservice.marketdata;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.havingExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.WireMockServer;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.instruments.InstrumentCatalog.Found;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchRequest;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.instruments.InstrumentKind;
import com.algotrade.orderservice.support.WireMocks;

/** Instrument lists read from market-data-service's internal API, with the service key. */
class MarketDataInstrumentsTest {

	static final String KEY = "internal-key-for-tests-0123456789abcdef";
	static final String LIST = "{\"brokerCode\":\"ZERODHA\",\"loadedAt\":\"2026-12-19T03:05:00Z\",\"count\":98000,"
			+ "\"fresh\":true,\"loading\":false,\"problem\":null}";
	static final String INFY = "{\"instrument\":\"NSE:INFY\",\"exchange\":\"NSE\",\"symbol\":\"INFY\",\"name\":\"INFOSYS\","
			+ "\"instrumentType\":\"EQ\",\"segment\":\"NSE\",\"expiry\":null,\"strike\":null,\"tickSize\":0.05,\"lotSize\":1,"
			+ "\"kind\":\"A_LATER_KIND\",\"addedLater\":\"ignored\"}";
	static WireMockServer marketData;

	MarketDataInstruments catalog;

	@BeforeAll
	static void start() {
		marketData = new WireMockServer(wireMockConfig().dynamicPort());
		marketData.start();
		WireMocks.warmUp(marketData);
	}

	@AfterAll
	static void stop() {
		marketData.stop();
	}

	@BeforeEach
	void setUp() {
		marketData.resetAll();
		catalog = new MarketDataInstruments(new MarketDataServiceProperties(URI.create(marketData.baseUrl()), KEY,
				Duration.ofSeconds(1)));
	}

	@Test
	void aSearchSendsTheWordsTheUserAndTheKey() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/search"))
				.willReturn(okJson("{\"items\":[" + INFY + "],\"list\":" + LIST + "}")));

		SearchResult result = catalog.search(7, "ZERODHA", new SearchRequest(List.of("NIFTY", "24000", "CE"), "NFO",
				java.util.Set.of(InstrumentKind.OPTION), "FNO", 20));

		assertThat(result.items()).singleElement().satisfies(i -> {
			assertThat(i.instrument()).isEqualTo("NSE:INFY");
			assertThat(i.tickSize()).isEqualByComparingTo(new BigDecimal("0.05"));
		});
		assertThat(result.list().loadedAt()).isEqualTo(Instant.parse("2026-12-19T03:05:00Z"));
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/instruments/search"))
				.withHeader("X-Internal-Key", equalTo(KEY))
				.withQueryParam("userId", equalTo("7"))
				.withQueryParam("broker", equalTo("ZERODHA"))
				.withQueryParam("exchange", equalTo("NFO"))
				.withQueryParam("limit", equalTo("20"))
				.withQueryParam("kind", equalTo("OPTION"))
				.withQueryParam("group", equalTo("FNO"))
				.withQueryParam("w", havingExactly("NIFTY", "24000", "CE")));
	}

	@Test
	void theReadyMadeListsAreThoseItHasNow() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/groups"))
				.willReturn(okJson("[{\"code\":\"BANK_NIFTY\",\"name\":\"Bank Nifty\",\"count\":14}]")));

		assertThat(catalog.groups("ZERODHA")).singleElement()
				.satisfies(g -> assertThat(g.name()).isEqualTo("Bank Nifty"));
	}

	@Test
	void aContractComesWithHowItSettlesAndSharesWithout() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/find")).willReturn(okJson("{\"item\":{"
				+ "\"instrument\":\"NFO:NIFTY26D2924100CE\",\"exchange\":\"NFO\",\"symbol\":\"NIFTY26D2924100CE\","
				+ "\"name\":\"NIFTY\",\"instrumentType\":\"CE\",\"segment\":\"NFO-OPT\",\"expiry\":\"2026-12-29\","
				+ "\"strike\":24100,\"tickSize\":0.05,\"lotSize\":75,\"settlement\":\"CASH\","
				+ "\"settlementSpot\":\"NSE:NIFTY 50\"},\"list\":" + LIST + "}")));

		var item = catalog.find(null, "ZERODHA", "NFO:NIFTY26D2924100CE").item();

		assertThat(item.settlement()).isEqualTo("CASH");
		assertThat(item.settlementSpot()).isEqualTo("NSE:NIFTY 50");
		assertThat(item.expiry()).isEqualTo(java.time.LocalDate.parse("2026-12-29"));

		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/search"))
				.willReturn(okJson("{\"items\":[" + INFY + "],\"list\":" + LIST + "}")));
		assertThat(catalog.search(7, "ZERODHA", new SearchRequest(List.of("INFY"), null, java.util.Set.of(), null, 20)).items()).singleElement()
				.satisfies(i -> assertThat(i.settlement()).isNull());
	}

	@Test
	void findNamesTheInstrumentOnceEncodedAndTheUserOnlyWhenGiven() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/find"))
				.willReturn(okJson("{\"item\":null,\"list\":" + LIST + "}")));

		Found found = catalog.find(null, "ZERODHA", "NSE:NIFTY 50");
		assertThat(found.item()).isNull();
		assertThat(found.list().fresh()).isTrue();
		catalog.find(7L, "ZERODHA", "NSE:INFY");
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/instruments/find"))
				.withQueryParam("i", equalTo("NSE:NIFTY 50")).withoutQueryParam("userId"));
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/instruments/find"))
				.withQueryParam("i", equalTo("NSE:INFY")).withQueryParam("userId", equalTo("7")));
	}

	@Test
	void statusAndRefresh() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/status")).willReturn(okJson(LIST)));
		marketData.stubFor(post(urlPathEqualTo("/internal/v1/instruments/refresh")).willReturn(okJson(LIST)));
		ListStatus status = catalog.status(7, "ZERODHA");
		assertThat(status.count()).isEqualTo(98000);
		catalog.refresh(7, "ZERODHA");
		marketData.verify(postRequestedFor(urlPathEqualTo("/internal/v1/instruments/refresh"))
				.withQueryParam("userId", equalTo("7")).withHeader("X-Internal-Key", equalTo(KEY)));
	}

	@Test
	void aRefusalCarriesItsWordsAndNoAnswerIsUnavailable() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/instruments/status")).willReturn(aResponse().withStatus(400)
				.withHeader("Content-Type", "application/problem+json")
				.withBody("{\"code\":\"INVALID\",\"detail\":\"market-data-service has Zerodha's data only.\"}")));
		assertThatThrownBy(() -> catalog.status(7, "UPSTOX")).isInstanceOfSatisfying(BrokerDataException.class, e -> {
			assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE);
			assertThat(e.getMessage()).contains("Zerodha's data only");
		});
		marketData.stop();
		try {
			assertThatThrownBy(() -> catalog.find(7L, "ZERODHA", "NSE:INFY")).isInstanceOfSatisfying(
					BrokerDataException.class, e -> assertThat(e.getMessage()).contains("did not answer"));
		} finally {
			marketData.start();
		}
	}

	@Test
	void withoutTheServiceKeyItDoesNotStart() {
		assertThatThrownBy(() -> new MarketDataInstruments(new MarketDataServiceProperties(URI.create(marketData.baseUrl()),
				"short", Duration.ofSeconds(1)))).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("INTERNAL_API_KEY");
	}
}
