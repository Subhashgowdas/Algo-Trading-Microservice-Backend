package com.algotrade.orderservice.broker.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.DayQuote;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.WireMocks;
import com.github.tomakehurst.wiremock.WireMockServer;

/** Zerodha prices read from market-data-service first, and from Kite when it cannot answer. */
class MarketDataServiceFeedTest {

	static final String KEY = "internal-key-for-tests-0123456789abcdef";
	static WireMockServer kite;
	static WireMockServer marketData;

	MutableClock clock = new MutableClock(Instant.parse("2026-12-18T04:00:00Z"), ZoneId.of("Asia/Kolkata"));
	ZerodhaData data;

	@BeforeAll
	static void start() {
		kite = new WireMockServer(wireMockConfig().dynamicPort());
		marketData = new WireMockServer(wireMockConfig().dynamicPort());
		kite.start();
		marketData.start();
		WireMocks.warmUp(kite);
		WireMocks.warmUp(marketData);
	}

	@AfterAll
	static void stop() {
		kite.stop();
		marketData.stop();
	}

	@BeforeEach
	void setUp() {
		kite.resetAll();
		marketData.resetAll();
		KiteSessions sessions = new KiteSessions() {
			@Override
			public Optional<KiteSession> find(long userId) {
				return Optional.of(new KiteSession("kite_api_key", "kite_access_token"));
			}

			@Override
			public void forget(long userId) {}
		};
		PriceFeed feed = new MarketDataServiceFeed(new MarketDataServiceProperties(URI.create(marketData.baseUrl()),
				Duration.ofSeconds(1)), new BrokerServiceProperties(URI.create("http://localhost:1"), KEY,
						Duration.ofSeconds(1), Duration.ofSeconds(60)), clock);
		data = new ZerodhaData(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "CNC", "-1",
				Duration.ofSeconds(1), Duration.ofMillis(800)), sessions, clock, feed);
	}

	static String quotes(String instrument, String last, String close, String at) {
		return "{\"broker\":\"ZERODHA\",\"quotes\":[{\"instrument\":\"" + instrument + "\",\"lastPrice\":" + last
				+ ",\"close\":" + close + ",\"source\":\"STREAM\",\"at\":\"" + at + "\"}],\"missing\":[]}";
	}

	@Test
	void pricesComeFromTheTickerWithTheServiceKeyAndKiteIsNotAsked() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes"))
				.willReturn(okJson(quotes("NSE:NIFTY 50", "24110.5", "24000", "2026-12-18T03:59:59Z"))));

		assertThat(data.quote(7, "NSE:NIFTY 50")).contains(new Quote("NSE:NIFTY 50", new BigDecimal("24110.5"),
				Instant.parse("2026-12-18T03:59:59Z")));
		clock.advance(Duration.ofSeconds(5));
		assertThat(data.dayQuotes(7, List.of("NSE:NIFTY 50"))).containsEntry("NSE:NIFTY 50", new DayQuote("NSE:NIFTY 50",
				new BigDecimal("24110.5"), new BigDecimal("24000"), Instant.parse("2026-12-18T03:59:59Z")));

		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/quotes"))
				.withHeader("X-Internal-Key", equalTo(KEY))
				.withQueryParam("userId", equalTo("7"))
				.withQueryParam("i", equalTo("NSE:NIFTY 50"))
				.withQueryParam("mode", equalTo("ltp")));
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void whenTheFeedCannotAnswerKiteIsAskedAsBefore() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes")).willReturn(aResponse().withStatus(503)
				.withHeader("Content-Type", "application/problem+json").withBody("{\"code\":\"ZERODHA_DATA_OFF\"}")));
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson(ZerodhaDataTest.ltp("NSE:INFY", "1500.55"))));

		assertThat(data.quote(7, "NSE:INFY")).contains(new Quote("NSE:INFY", new BigDecimal("1500.55"), clock.instant()));
		kite.verify(getRequestedFor(urlPathEqualTo("/quote/ltp")));
	}

	@Test
	void anInstrumentTheFeedHasNoPriceForIsAskedOfKite() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes"))
				.willReturn(okJson("{\"broker\":\"ZERODHA\",\"quotes\":[],\"missing\":[\"NSE:INFY\"]}")));
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson(ZerodhaDataTest.ltp("NSE:INFY", "1500.55"))));

		assertThat(data.quote(7, "NSE:INFY")).map(Quote::lastPrice).contains(new BigDecimal("1500.55"));
	}

	@Test
	void noLoginThereIsNoLoginHere() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes")).willReturn(aResponse().withStatus(409)
				.withHeader("Content-Type", "application/problem+json")
				.withBody("{\"code\":\"BROKER_LOGIN_NEEDED\",\"detail\":\"Log in to Zerodha.\"}")));

		assertThatThrownBy(() -> data.quote(7, "NSE:INFY")).isInstanceOf(BrokerDataException.class)
				.hasFieldOrPropertyWithValue("reason", Reason.NOT_LOGGED_IN);
		assertThat(kite.getAllServeEvents()).isEmpty();
	}
}
