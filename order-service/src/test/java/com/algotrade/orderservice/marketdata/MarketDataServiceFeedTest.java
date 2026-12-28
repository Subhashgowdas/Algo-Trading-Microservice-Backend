package com.algotrade.orderservice.marketdata;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.havingExactly;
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
import java.util.Map;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.WireMocks;

/**
 * A live broker's prices, read from market-data-service and nowhere else: when it cannot answer there is no
 * price, never one read around it.
 */
class MarketDataServiceFeedTest {

	static final String KEY = "internal-key-for-tests-0123456789abcdef";
	static WireMockServer marketData;

	MutableClock clock = new MutableClock(Instant.parse("2026-12-18T04:00:00Z"), ZoneId.of("Asia/Kolkata"));
	MarketDataPrices prices;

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
		prices = new MarketDataPrices(new MarketDataServiceFeed("ZERODHA", new MarketDataServiceProperties(
				URI.create(marketData.baseUrl()), KEY, Duration.ofSeconds(1)), clock), clock);
	}

	static String quotes(String instrument, String last, String close, String at) {
		return "{\"broker\":\"ZERODHA\",\"quotes\":[{\"instrument\":\"" + instrument + "\",\"lastPrice\":" + last
				+ ",\"close\":" + close + ",\"source\":\"STREAM\",\"at\":\"" + at + "\"}],\"missing\":[]}";
	}

	static void answer(String body) {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes")).willReturn(okJson(body)));
	}

	static void down() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes")).willReturn(aResponse().withStatus(503)
				.withHeader("Content-Type", "application/problem+json").withBody("{\"code\":\"MARKET_DATA_OFF\"}")));
	}

	int asked() {
		return marketData.findAll(getRequestedFor(urlPathEqualTo("/internal/v1/quotes"))).size();
	}

	@Test
	void pricesComeFromTheTickerWithTheServiceKey() {
		answer(quotes("NSE:NIFTY 50", "24110.5", "24000", "2026-12-18T03:59:59Z"));

		assertThat(prices.quote(7, "NSE:NIFTY 50")).contains(new Quote("NSE:NIFTY 50", new BigDecimal("24110.5"),
				Instant.parse("2026-12-18T03:59:59Z")));
		clock.advance(Duration.ofSeconds(5));
		assertThat(prices.dayQuotes(7, List.of("NSE:NIFTY 50"))).containsEntry("NSE:NIFTY 50", new DayQuote(
				"NSE:NIFTY 50", new BigDecimal("24110.5"), new BigDecimal("24000"), Instant.parse("2026-12-18T03:59:59Z")));

		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/quotes"))
				.withHeader("X-Internal-Key", equalTo(KEY))
				.withQueryParam("userId", equalTo("7"))
				.withQueryParam("broker", equalTo("ZERODHA"))
				.withQueryParam("i", equalTo("NSE:NIFTY 50"))
				.withQueryParam("mode", equalTo("ltp")));
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/quotes")).withQueryParam("mode", equalTo("quote")));
	}

	@Test
	void anInstrumentNotTradedForAWhileHasThePriceOfNowWhileItsStreamIsLive() {
		answer(quotes("NFO:NIFTY26DEC26000CE", "4.5", "5", "2026-12-18T03:40:00Z").replace("\"at\":", "\"asOf\":\"2026-12-18T03:59:59Z\",\"at\":"));

		assertThat(prices.quote(7, "NFO:NIFTY26DEC26000CE")).get().extracting(Quote::at)
				.isEqualTo(Instant.parse("2026-12-18T03:59:59Z"));
	}

	@Test
	void aSymbolWithAnAmpersandOrASpaceIsOneValue() {
		answer(quotes("NSE:M&M", "3100", "3050", "2026-12-18T03:59:59Z"));

		assertThat(prices.quote(7, "NSE:M&M")).isPresent();
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/quotes")).withQueryParam("i", equalTo("NSE:M&M")));
	}

	@Test
	void whenTheServiceCannotAnswerThereIsNoPrice() {
		down();

		assertThatThrownBy(() -> prices.quote(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
		assertThat(prices.read(7, List.of("NSE:INFY"))).satisfies(read -> {
			assertThat(read.quotes()).isEmpty();
			assertThat(read.note()).contains("503");
			assertThat(read.loginNeeded()).isFalse();
		});
	}

	@Test
	void anInstrumentTheServiceHasNoPriceForHasNone() {
		answer("{\"broker\":\"ZERODHA\",\"quotes\":[],\"missing\":[\"NSE:NOSUCHCO\"]}");

		assertThat(prices.quote(7, "NSE:NOSUCHCO")).isEmpty();
		assertThat(prices.dayQuotes(7, List.of("NSE:NOSUCHCO"))).isEmpty();
	}

	@Test
	void aZeroPriceIsNeverUsed() {
		answer(quotes("NSE:INFY", "0", "1500", "2026-12-18T03:59:59Z"));

		assertThat(prices.quote(7, "NSE:INFY")).isEmpty();
	}

	@Test
	void noLoginThereIsNoLoginHere() {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/quotes")).willReturn(aResponse().withStatus(409)
				.withHeader("Content-Type", "application/problem+json")
				.withBody("{\"code\":\"BROKER_LOGIN_NEEDED\",\"detail\":\"Log in to Zerodha.\"}")));

		assertThatThrownBy(() -> prices.quote(7, "NSE:INFY")).isInstanceOf(BrokerDataException.class)
				.hasFieldOrPropertyWithValue("reason", Reason.NOT_LOGGED_IN);
		PriceRead read = prices.read(7, List.of("NSE:INFY"));
		assertThat(read.loginNeeded()).isTrue();
		assertThat(read.note()).isEqualTo("Log in to Zerodha.");
	}

	@Test
	void aPriceIsKeptOneSecondPerUser() {
		answer(quotes("NSE:INFY", "1500", "1490", "2026-12-18T03:59:59Z"));

		prices.quote(7, "NSE:INFY");
		prices.quote(8, "NSE:INFY"); // another user: read with their own login, never given user 7's
		prices.quote(7, "NSE:INFY");
		assertThat(asked()).isEqualTo(2);

		clock.advance(Duration.ofSeconds(1));
		prices.quote(7, "NSE:INFY");
		assertThat(asked()).isEqualTo(3);
	}

	@Test
	void dayQuotesAreKeptTwoSecondsAndOnlyWhatIsMissingIsAsked() {
		answer("{\"broker\":\"ZERODHA\",\"quotes\":[{\"instrument\":\"NSE:INFY\",\"lastPrice\":1510.5,\"close\":1500},"
				+ "{\"instrument\":\"NSE:NIFTY 50\",\"lastPrice\":25728.55,\"close\":25660.25}],\"missing\":[]}");

		prices.dayQuotes(7, List.of("NSE:INFY"));
		clock.advance(Duration.ofSeconds(1));
		prices.dayQuotes(7, List.of("NSE:INFY"));
		assertThat(asked()).isEqualTo(1);

		Map<String, DayQuote> both = prices.dayQuotes(7, List.of("NSE:INFY", "NSE:NIFTY 50"));
		assertThat(both).containsOnlyKeys("NSE:INFY", "NSE:NIFTY 50");
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/quotes"))
				.withQueryParam("i", havingExactly("NSE:NIFTY 50")));

		clock.advance(Duration.ofSeconds(2));
		prices.dayQuotes(7, List.of("NSE:INFY", "NSE:NIFTY 50"));
		assertThat(asked()).isEqualTo(3);
	}

	@Test
	void whenTheServiceStopsAnsweringTheLastDayQuotesServeForThirtySeconds() {
		answer(quotes("NSE:INFY", "1510.5", "1500", "2026-12-18T03:59:59Z"));
		prices.dayQuotes(7, List.of("NSE:INFY"));
		down();

		clock.advance(Duration.ofSeconds(20));
		assertThat(prices.dayQuotes(7, List.of("NSE:INFY")).get("NSE:INFY").at()).isBefore(clock.instant());
		assertThatThrownBy(() -> prices.dayQuotes(8, List.of("NSE:INFY"))).isInstanceOfSatisfying(
				BrokerDataException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));

		clock.advance(Duration.ofSeconds(15));
		assertThatThrownBy(() -> prices.dayQuotes(7, List.of("NSE:INFY"))).isInstanceOfSatisfying(
				BrokerDataException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	@Test
	void aBrokerTheServiceDoesNotServeHasNoPrices() {
		var off = MarketDataPrices.off("Live prices are off here.");

		assertThatThrownBy(() -> off.quote(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
		assertThat(off.read(7, List.of("NSE:INFY")).note()).isEqualTo("Live prices are off here.");
	}

	@Test
	void withoutTheServiceKeyItDoesNotStart() {
		assertThatThrownBy(() -> new MarketDataServiceFeed("ZERODHA", new MarketDataServiceProperties(URI.create(
				marketData.baseUrl()), "short", Duration.ofSeconds(1)), clock))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("INTERNAL_API_KEY");
	}

	// ---------------------------------------------------------------- settlement prices

	static final java.time.LocalDate EXPIRY = java.time.LocalDate.parse("2026-12-29");

	static void settlement(int status, String body) {
		marketData.stubFor(get(urlPathEqualTo("/internal/v1/settlement-prices")).willReturn(aResponse().withStatus(status)
				.withHeader("Content-Type", status == 200 ? "application/json" : "application/problem+json").withBody(body)));
	}

	@Test
	void aSettlementPriceIsTheVerifiedCloseOfTheSpotAskedWithTheServiceKey() {
		settlement(200, "{\"instrument\":\"NSE:NIFTY 50\",\"day\":\"2026-12-29\",\"price\":24187.35,\"known\":true,"
				+ "\"verified\":true,\"source\":\"Kite day close of NSE:NIFTY 50 on 2026-12-29\",\"note\":null}");

		var price = prices.settlementPrice(7, "NSE:NIFTY 50", EXPIRY).orElseThrow();

		assertThat(price.spot()).isEqualTo("NSE:NIFTY 50");
		assertThat(price.price()).isEqualByComparingTo("24187.35");
		assertThat(price.verified()).isTrue();
		assertThat(price.source()).isEqualTo("Kite day close of NSE:NIFTY 50 on 2026-12-29");
		marketData.verify(getRequestedFor(urlPathEqualTo("/internal/v1/settlement-prices"))
				.withHeader("X-Internal-Key", equalTo(KEY))
				.withQueryParam("userId", equalTo("7"))
				.withQueryParam("broker", equalTo("ZERODHA")).withQueryParam("instrument", equalTo("NSE:NIFTY 50"))
				.withQueryParam("day", equalTo("2026-12-29")));
	}

	@Test
	void aCloseNotKnownYetIsEmptyAndAnUnverifiedOneSaysSo() {
		settlement(200, "{\"instrument\":\"NSE:NIFTY 50\",\"price\":null,\"known\":false,\"verified\":false,"
				+ "\"note\":\"taken once that day is over\"}");
		assertThat(prices.settlementPrice(7, "NSE:NIFTY 50", EXPIRY)).isEmpty();

		settlement(200, "{\"instrument\":\"NSE:NIFTY 50\",\"price\":24187.35,\"known\":true,\"verified\":false}");
		assertThat(prices.settlementPrice(7, "NSE:NIFTY 50", EXPIRY)).hasValueSatisfying(p -> assertThat(p.verified()).isFalse());
	}

	@Test
	void aSettlementTheServiceRefusesSaysWhy() {
		settlement(400, "{\"code\":\"INVALID_REQUEST\",\"detail\":\"A settlement price is the close of an NSE or BSE instrument.\"}");

		assertThatThrownBy(() -> prices.settlementPrice(7, "MCX:CRUDEOIL", EXPIRY))
				.isInstanceOf(BrokerDataException.class).hasFieldOrPropertyWithValue("reason", Reason.UNAVAILABLE)
				.hasMessage("A settlement price is the close of an NSE or BSE instrument.");

		settlement(409, "{\"code\":\"BROKER_LOGIN_NEEDED\",\"detail\":\"Log in to Zerodha.\"}");
		assertThatThrownBy(() -> prices.settlementPrice(7, "NSE:NIFTY 50", EXPIRY))
				.hasFieldOrPropertyWithValue("reason", Reason.NOT_LOGGED_IN);

		settlement(503, "{\"code\":\"MARKET_DATA_OFF\"}");
		assertThatThrownBy(() -> prices.settlementPrice(7, "NSE:NIFTY 50", EXPIRY))
				.hasFieldOrPropertyWithValue("reason", Reason.UNAVAILABLE);
	}
}
