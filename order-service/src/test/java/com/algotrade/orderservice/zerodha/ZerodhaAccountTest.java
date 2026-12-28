package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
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
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.DirectRoute;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/** Funds from a simulated Kite, as the discipline engine gets them; prices come from market-data-service. */
class ZerodhaAccountTest {

	static WireMockServer kite;

	MutableClock clock = new MutableClock(Instant.parse("2026-12-18T04:00:00Z"), ZoneId.of("Asia/Kolkata"));
	Optional<BrokerSession> session = Optional.of(new BrokerSession("kite_api_key", "kite_access_token"));
	List<Long> forgotten = new ArrayList<>();
	/** Users with no Kite session today. */
	java.util.Set<Long> loggedOut = new java.util.HashSet<>();
	ZerodhaAccount data;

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
		BrokerSessions sessions = new BrokerSessions() {
			@Override
			public Optional<BrokerSession> find(long userId) {
				return loggedOut.contains(userId) ? Optional.empty() : session;
			}

			@Override
			public void forget(long userId) {
				forgotten.add(userId);
			}
		};
		data = account(sessions);
	}

	ZerodhaAccount account(BrokerSessions sessions) {
		return new ZerodhaAccount(new BrokerCalls(new DirectRoute(new ZerodhaProperties(true, URI.create(kite.baseUrl()),
				"CNC", "-1", Duration.ofSeconds(1), Duration.ofMillis(800)).address(), sessions,
				new KiteAnswers()), new KiteAnswers()), clock);
	}

	static final String MARGINS = """
			{"status":"success","data":{"enabled":true,"net":245310.75,
			 "available":{"adhoc_margin":0,"cash":250000,"opening_balance":250000,"live_balance":245310.75,
			  "collateral":0,"intraday_payin":0},
			 "utilised":{"debits":4689.25,"exposure":0,"m2m_realised":0,"m2m_unrealised":0,"option_premium":0,
			  "payout":0,"span":0,"holding_sales":0,"turnover":0,"liquid_collateral":0,"stock_collateral":0,
			  "delivery":4689.25}}}""";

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

	// ---------------------------------------------------------------- one order's margin

	static final MarginOrder INFY_MIS = new MarginOrder("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, Product.MIS, 10,
			new BigDecimal("1500"), null);

	@Test
	void oneOrdersMarginIsKitesTotalForItCountingOpenPositions() {
		kite.stubFor(post(urlPathEqualTo("/margins/orders")).willReturn(okJson("""
				{"status":"success","data":[{"type":"equity","tradingsymbol":"INFY","exchange":"NSE",
				 "span":0,"exposure":0,"option_premium":0,"additional":0,"bo":0,"cash":0,"var":3000,
				 "total":3000.5}]}""")));

		assertThat(data.requiredMargin(7, INFY_MIS)).hasValueSatisfying(m -> assertThat(m).isEqualByComparingTo("3000.5"));

		kite.verify(postRequestedFor(urlPathEqualTo("/margins/orders")).withRequestBody(equalToJson("""
				[{"exchange":"NSE","tradingsymbol":"INFY","transaction_type":"BUY","variety":"regular","product":"MIS",
				  "order_type":"LIMIT","quantity":10,"price":1500,"trigger_price":0}]""", true, true)));
	}

	@Test
	void theSameOrderIsPricedOnceInTwoSeconds() {
		kite.stubFor(post(urlPathEqualTo("/margins/orders")).willReturn(okJson(
				"{\"status\":\"success\",\"data\":[{\"total\":3000}]}")));

		data.requiredMargin(7, INFY_MIS);
		data.requiredMargin(7, INFY_MIS);
		data.requiredMargin(8, INFY_MIS);
		assertThat(kite.findAll(postRequestedFor(urlPathEqualTo("/margins/orders")))).hasSize(2);

		clock.advance(Duration.ofSeconds(2));
		data.requiredMargin(7, INFY_MIS);
		assertThat(kite.findAll(postRequestedFor(urlPathEqualTo("/margins/orders")))).hasSize(3);
	}

	@Test
	void aMarginWithoutATotalIsNotGuessed() {
		kite.stubFor(post(urlPathEqualTo("/margins/orders")).willReturn(okJson("{\"status\":\"success\",\"data\":[]}")));

		assertThatThrownBy(() -> data.requiredMargin(7, INFY_MIS)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	@Test
	void aMarginKiteRefusesIsUnavailable() {
		kite.stubFor(post(urlPathEqualTo("/margins/orders")).willReturn(aResponse().withStatus(400).withBody(
				"{\"status\":\"error\",\"error_type\":\"InputException\",\"message\":\"Invalid tradingsymbol.\"}")));

		assertThatThrownBy(() -> data.requiredMargin(7, INFY_MIS)).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	// ---------------------------------------------------------------- failures

	@Test
	void withoutALoginItSaysLogIn() {
		session = Optional.empty();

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
		kite.stubFor(get("/user/margins/equity").willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
		kite.stubFor(get("/user/margins/commodity").willReturn(aResponse().withStatus(503)));

		assertThatThrownBy(() -> data.availableFunds(7, "NSE:INFY")).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
		assertThatThrownBy(() -> data.availableFunds(7, "MCX:GOLD26FEBFUT")).isInstanceOfSatisfying(
				BrokerDataException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}

	@Test
	void brokerServiceDownIsUnavailableNotLoggedOut() {
		BrokerSessions broken = userId -> {
			throw new IllegalStateException("broker-service cannot be reached");
		};
		ZerodhaAccount withBrokenSessions = account(broken);

		assertThatThrownBy(() -> withBrokenSessions.availableFunds(7, "NSE:INFY")).isInstanceOfSatisfying(
				BrokerDataException.class, e -> assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE));
	}
}
