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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.WireMocks;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;

/** Prices and funds from a simulated Kite, as the discipline engine gets them. */
class ZerodhaDataTest {

	static WireMockServer kite;

	MutableClock clock = new MutableClock(Instant.parse("2026-12-18T04:00:00Z"), ZoneId.of("Asia/Kolkata"));
	Optional<KiteSession> session = Optional.of(new KiteSession("kite_api_key", "kite_access_token"));
	List<Long> forgotten = new ArrayList<>();
	ZerodhaData data;

	@BeforeAll
	static void start() {
		kite = new WireMockServer(wireMockConfig().dynamicPort());
		kite.start();
		WireMocks.warmUp(kite);
	}

	@AfterAll
	static void stop() {
		kite.stop();
	}

	@BeforeEach
	void setUp() {
		kite.resetAll();
		KiteSessions sessions = new KiteSessions() {
			@Override
			public Optional<KiteSession> find(long userId) {
				return session;
			}

			@Override
			public void forget(long userId) {
				forgotten.add(userId);
			}
		};
		data = new ZerodhaData(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "CNC", "-1",
				Duration.ofSeconds(1), Duration.ofMillis(800)), sessions, clock);
	}

	static String ltp(String instrument, String price) {
		return "{\"status\":\"success\",\"data\":{\"" + instrument + "\":{\"instrument_token\":408065,\"last_price\":"
				+ price + "}}}";
	}

	static final String MARGINS = """
			{"status":"success","data":{"enabled":true,"net":245310.75,
			 "available":{"adhoc_margin":0,"cash":250000,"opening_balance":250000,"live_balance":245310.75,
			  "collateral":0,"intraday_payin":0},
			 "utilised":{"debits":4689.25,"exposure":0,"m2m_realised":0,"m2m_unrealised":0,"option_premium":0,
			  "payout":0,"span":0,"holding_sales":0,"turnover":0,"liquid_collateral":0,"stock_collateral":0,
			  "delivery":4689.25}}}""";

	// ---------------------------------------------------------------- price

	@Test
	void thePriceIsKitesLastTradedPriceAsOfNow() {
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson(ltp("NSE:INFY", "1500.55"))));

		assertThat(data.quote(7, "NSE:INFY"))
				.contains(new Quote("NSE:INFY", new BigDecimal("1500.55"), clock.instant()));
		kite.verify(getRequestedFor(urlPathEqualTo("/quote/ltp")).withQueryParam("i", equalTo("NSE:INFY"))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token"))
				.withHeader("X-Kite-Version", equalTo("3")));
	}

	@Test
	void aSymbolWithAnAmpersandIsOneValue() {
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson(ltp("NSE:M&M", "3100"))));

		assertThat(data.quote(7, "NSE:M&M")).isPresent();
		kite.verify(getRequestedFor(urlPathEqualTo("/quote/ltp")).withQueryParam("i", equalTo("NSE:M&M")));
	}

	@Test
	void anInstrumentKiteDoesNotKnowHasNoPrice() {
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson("{\"status\":\"success\",\"data\":{}}")));

		assertThat(data.quote(7, "NSE:NOSUCHCO")).isEmpty();
	}

	@Test
	void aPriceIsKeptOneSecondBecauseKiteAllowsOneQuoteASecond() {
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson(ltp("NSE:INFY", "1500"))));

		data.quote(7, "NSE:INFY");
		data.quote(8, "NSE:INFY"); // another user: the same market
		clock.advance(Duration.ofMillis(999));
		data.quote(7, "NSE:INFY");
		assertThat(kite.findAll(getRequestedFor(urlPathEqualTo("/quote/ltp")))).hasSize(1);

		clock.advance(Duration.ofMillis(2));
		data.quote(7, "NSE:INFY");
		assertThat(kite.findAll(getRequestedFor(urlPathEqualTo("/quote/ltp")))).hasSize(2);
	}

	@Test
	void aZeroOrMissingPriceIsNeverUsed() {
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(okJson(ltp("NSE:INFY", "0"))));
		assertThatThrownBy(() -> data.quote(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	// ---------------------------------------------------------------- funds

	@Test
	void fundsAreTheSegmentsNetMargin() {
		kite.stubFor(get("/user/margins/equity").willReturn(okJson(MARGINS)));
		kite.stubFor(get("/user/margins/commodity").willReturn(okJson(MARGINS.replace("245310.75,", "50000,"))));

		assertThat(data.availableFunds(7, "NSE:INFY")).isEqualByComparingTo("245310.75");
		assertThat(data.availableFunds(7, null)).isEqualByComparingTo("245310.75");
		assertThat(data.availableFunds(7, "MCX:CRUDEOIL26JANFUT")).isEqualByComparingTo("50000");
	}

	@Test
	void fundsAreKeptTwoSecondsPerUser() {
		kite.stubFor(get("/user/margins/equity").willReturn(okJson(MARGINS)));

		data.availableFunds(7, "NSE:INFY");
		data.availableFunds(7, "NSE:TCS");
		data.availableFunds(8, "NSE:INFY");
		assertThat(kite.findAll(getRequestedFor(urlPathEqualTo("/user/margins/equity")))).hasSize(2);

		clock.advance(Duration.ofSeconds(2));
		data.availableFunds(7, "NSE:INFY");
		assertThat(kite.findAll(getRequestedFor(urlPathEqualTo("/user/margins/equity")))).hasSize(3);
	}

	@Test
	void fundsWithoutANetFigureAreNotGuessed() {
		kite.stubFor(get("/user/margins/equity").willReturn(okJson("{\"status\":\"success\",\"data\":{\"enabled\":true}}")));
		assertThatThrownBy(() -> data.availableFunds(7, "NSE:INFY")).isInstanceOf(BrokerDataException.class);
	}

	// ---------------------------------------------------------------- failures

	@Test
	void withoutALoginItSaysLogIn() {
		session = Optional.empty();

		assertThatThrownBy(() -> data.quote(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.NOT_LOGGED_IN));
		assertThatThrownBy(() -> data.availableFunds(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.NOT_LOGGED_IN));
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void aRefusedTokenSaysLogInAndIsForgotten() {
		kite.stubFor(get("/user/margins/equity").willReturn(aResponse().withStatus(403).withBody(
				"{\"status\":\"error\",\"error_type\":\"TokenException\",\"message\":\"Token is invalid or has expired.\"}")));

		assertThatThrownBy(() -> data.availableFunds(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.NOT_LOGGED_IN));
		assertThat(forgotten).containsExactly(7L);
	}

	@Test
	void anythingElseIsUnavailableNeverAMadeUpNumber() {
		kite.stubFor(get(urlPathEqualTo("/quote/ltp")).willReturn(aResponse().withStatus(429).withBody(
				"{\"status\":\"error\",\"error_type\":\"NetworkException\",\"message\":\"Too many requests\"}")));
		kite.stubFor(get("/user/margins/equity").willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
		kite.stubFor(get("/user/margins/commodity").willReturn(aResponse().withStatus(503)));

		assertThatThrownBy(() -> data.quote(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.getMessage()).contains("too many requests"));
		assertThatThrownBy(() -> data.availableFunds(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
		assertThatThrownBy(() -> data.availableFunds(7, "MCX:GOLD26FEBFUT")).isInstanceOfSatisfying(
				BrokerDataException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	@Test
	void brokerServiceDownIsUnavailableNotLoggedOut() {
		KiteSessions broken = userId -> {
			throw new KiteException("broker-service cannot be reached");
		};
		ZerodhaData withBrokenSessions = new ZerodhaData(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "CNC",
				"-1", Duration.ofSeconds(1), Duration.ofMillis(800)), broken, clock);

		assertThatThrownBy(() -> withBrokenSessions.quote(7, "NSE:INFY")).isInstanceOfSatisfying(
				BrokerDataException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}
}
