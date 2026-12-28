package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.algotrade.orderservice.broker.http.BrokerReadException;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * The Zerodha adapter against a simulated Kite Connect v3: what it sends, and what each of Kite's
 * answers becomes. The rule above all: a send is made once, and anything short of a clear answer
 * is Unknown, never a retry.
 */
class ZerodhaContractTest {

	static final long USER = 7;
	static final BrokerSession SESSION = new BrokerSession("kite_api_key", "kite_access_token");
	static final Duration READ_TIMEOUT = Duration.ofMillis(800);

	static WireMockServer kite;

	Optional<BrokerSession> session = Optional.of(SESSION);
	ZerodhaOrders broker;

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
	void reset() {
		kite.resetAll();
		broker = broker(kite, () -> session).orders();
	}

	static ZerodhaBroker broker(WireMockServer server, java.util.function.Supplier<Optional<BrokerSession>> sessions) {
		ZerodhaProperties properties = new ZerodhaProperties(true, URI.create(server.baseUrl()), "CNC", "-1",
				Duration.ofSeconds(1), READ_TIMEOUT);
		return new ZerodhaBroker(properties, userId -> sessions.get(), TestBrokers.NO_PRICES, Clock.systemUTC());
	}

	static OrderRequest request(OrderType type, String limit, String trigger) {
		return new OrderRequest(USER, "AT0ABC123XYZ45", "NSE:INFY", OrderSide.BUY, type, 1,
				limit == null ? null : new BigDecimal(limit), trigger == null ? null : new BigDecimal(trigger));
	}

	/** Cancelling a regular order that is open. */
	static CancelRequest regular(String brokerOrderId) {
		return new CancelRequest(USER, brokerOrderId, Variety.REGULAR, "OPEN");
	}

	static String error(String type, String message) {
		return "{\"status\":\"error\",\"message\":\"" + message + "\",\"error_type\":\"" + type + "\",\"data\":null}";
	}

	// ---------------------------------------------------------------- what is sent

	@Test
	void aMarketOrderIsSentAsKiteExpectsWithMarketProtection() {
		kite.stubFor(post("/orders/regular").willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"151220000000000\"}}")));

		SendResult result = broker.place(request(OrderType.MARKET, null, null));

		assertThat(result).isEqualTo(new SendResult.Accepted("151220000000000"));
		kite.verify(1, postRequestedFor(urlEqualTo("/orders/regular"))
				.withHeader("X-Kite-Version", equalTo("3"))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token"))
				.withHeader("Content-Type", containing("application/x-www-form-urlencoded"))
				.withFormParam("exchange", equalTo("NSE"))
				.withFormParam("tradingsymbol", equalTo("INFY"))
				.withFormParam("transaction_type", equalTo("BUY"))
				.withFormParam("quantity", equalTo("1"))
				.withFormParam("product", equalTo("CNC"))
				.withFormParam("validity", equalTo("DAY"))
				.withFormParam("order_type", equalTo("MARKET"))
				.withFormParam("market_protection", equalTo("-1"))
				.withFormParam("tag", equalTo("AT0ABC123XYZ45"))
				.withFormParam("price", absent())
				.withFormParam("trigger_price", absent()));
	}

	@Test
	void aLimitOrderCarriesItsPriceAndAStopItsTrigger() {
		kite.stubFor(post("/orders/regular").willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"1\"}}")));

		broker.place(request(OrderType.LIMIT, "1500.50", null));
		broker.place(new OrderRequest(USER, "AT0ABC123XYZ46", "NFO:NIFTY26DECFUT", OrderSide.SELL, OrderType.SL_M, 75,
				null, new BigDecimal("24100.00"), OrderOptions.regular(Product.NRML)));

		kite.verify(postRequestedFor(urlEqualTo("/orders/regular"))
				.withFormParam("order_type", equalTo("LIMIT"))
				.withFormParam("price", equalTo("1500.5"))
				.withFormParam("market_protection", absent()));
		kite.verify(postRequestedFor(urlEqualTo("/orders/regular"))
				.withFormParam("exchange", equalTo("NFO"))
				.withFormParam("tradingsymbol", equalTo("NIFTY26DECFUT"))
				.withFormParam("transaction_type", equalTo("SELL"))
				.withFormParam("quantity", equalTo("75"))
				.withFormParam("order_type", equalTo("SL-M"))
				.withFormParam("trigger_price", equalTo("24100"))
				.withFormParam("market_protection", equalTo("-1")));
	}

	@Test
	void whatZerodhaCannotTakeIsNeverSent() {
		SendResult badExchange = broker.place(new OrderRequest(USER, "AT0ABC123XYZ45", "NYSE:IBM", OrderSide.BUY,
				OrderType.MARKET, 1, null, null));
		SendResult noPrice = broker.place(request(OrderType.LIMIT, null, null));
		SendResult noTrigger = broker.place(request(OrderType.SL_M, null, null));

		assertThat(badExchange).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.message()).startsWith("Not sent").contains("NYSE:IBM"));
		assertThat(noPrice).isInstanceOf(SendResult.Rejected.class);
		assertThat(noTrigger).isInstanceOf(SendResult.Rejected.class);
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void withoutATodayLoginNothingIsSent() {
		session = Optional.empty();

		assertThat(broker.place(request(OrderType.MARKET, null, null)))
				.isEqualTo(new SendResult.Rejected(ErrorCategory.SESSION_EXPIRED, "Not logged in to Zerodha today: log in first."));
		assertThat(broker.cancel(regular("151220000000000"))).isInstanceOf(SendResult.Rejected.class);
		assertThatThrownBy(() -> broker.findByTag(USER, "AT0ABC123XYZ45")).isInstanceOf(BrokerReadException.class);
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	// ---------------------------------------------------------------- what each answer means

	static Stream<Arguments> answers() {
		Object rejected = ErrorCategory.REJECTED_BY_BROKER;
		return Stream.of(
				Arguments.of(403, error("TokenException", "Incorrect `api_key` or `access_token`."), ErrorCategory.SESSION_EXPIRED),
				Arguments.of(400, error("InputException", "Invalid `tradingsymbol`."), rejected),
				Arguments.of(400, error("MarginException", "Insufficient funds. Required margin is 1500.00"), rejected),
				Arguments.of(400, error("OrderException", "Order price is outside the circuit limits."), rejected),
				Arguments.of(403, error("PermissionException", "Orders are allowed only from a whitelisted IP."), rejected),
				Arguments.of(400, "<html>Bad Request</html>", rejected),
				Arguments.of(429, error("NetworkException", "Too many requests"), ErrorCategory.RATE_LIMITED),
				Arguments.of(500, error("GeneralException", "Something went wrong"), null),
				Arguments.of(502, error("NetworkException", "Exchange gateway did not respond"), null),
				Arguments.of(503, "<html>Service Unavailable</html>", null),
				Arguments.of(504, "", null),
				Arguments.of(200, "{\"status\":\"success\",\"data\":{}}", null),
				Arguments.of(200, "not json at all", null));
	}

	/** {@code category} null: Unknown (it may have gone through). Every answer: one request, no retry. */
	@ParameterizedTest(name = "HTTP {0} {1}")
	@MethodSource("answers")
	void eachKiteAnswerMapsToExactlyOneResultAndIsNeverRetried(int status, String body, ErrorCategory category) {
		kite.stubFor(post("/orders/regular").willReturn(aResponse().withStatus(status)
				.withHeader("Content-Type", "application/json").withBody(body)));

		SendResult result = broker.place(request(OrderType.MARKET, null, null));

		if (category == null) {
			assertThat(result).isInstanceOf(SendResult.Unknown.class);
		} else {
			assertThat(result).isInstanceOfSatisfying(SendResult.Rejected.class,
					r -> assertThat(r.category()).isEqualTo(category));
		}
		kite.verify(1, postRequestedFor(urlEqualTo("/orders/regular")));
	}

	@Test
	void kitesReasonIsKeptForTheTrader() {
		kite.stubFor(post("/orders/regular").willReturn(aResponse().withStatus(400)
				.withBody(error("MarginException", "Insufficient funds. Required margin is 1500.00"))));

		assertThat(broker.place(request(OrderType.MARKET, null, null))).isEqualTo(new SendResult.Rejected(
				ErrorCategory.REJECTED_BY_BROKER, "Insufficient funds. Required margin is 1500.00"));
	}

	@Test
	void aSlowAnswerIsUnknownAndNotSentAgain() {
		kite.stubFor(post("/orders/regular").willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"9\"}}")
				.withFixedDelay((int) READ_TIMEOUT.toMillis() + 700)));

		long started = System.nanoTime();
		SendResult result = broker.place(request(OrderType.MARKET, null, null));

		assertThat(result).isInstanceOf(SendResult.Unknown.class);
		assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(READ_TIMEOUT.plusSeconds(1));
		kite.verify(1, postRequestedFor(urlEqualTo("/orders/regular")));
	}

	@Test
	void aDroppedConnectionIsUnknown() {
		kite.stubFor(post("/orders/regular").willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
		assertThat(broker.place(request(OrderType.MARKET, null, null))).isInstanceOf(SendResult.Unknown.class);

		kite.stubFor(post("/orders/regular").willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));
		assertThat(broker.place(request(OrderType.MARKET, null, null))).isInstanceOf(SendResult.Unknown.class);
	}

	@Test
	void anUnreachableKiteIsUnknown() {
		WireMockServer gone = new WireMockServer(wireMockConfig().dynamicPort());
		gone.start();
		ZerodhaBroker toNowhere = broker(gone, () -> session);
		gone.stop();

		assertThat(toNowhere.orders().place(request(OrderType.MARKET, null, null))).isInstanceOf(SendResult.Unknown.class);
	}

	// ---------------------------------------------------------------- cancel

	@Test
	void cancelDeletesTheRegularOrder() {
		kite.stubFor(delete("/orders/regular/151220000000000")
				.willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"151220000000000\"}}")));

		assertThat(broker.cancel(regular("151220000000000"))).isEqualTo(new SendResult.Accepted("151220000000000"));
		kite.verify(1, deleteRequestedFor(urlEqualTo("/orders/regular/151220000000000"))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token")));
	}

	@Test
	void aCancelKiteRefusesOrDoesNotAnswer() {
		kite.stubFor(delete("/orders/regular/1").willReturn(aResponse().withStatus(400)
				.withBody(error("OrderException", "Order cannot be cancelled as it is already COMPLETE."))));
		kite.stubFor(delete("/orders/regular/2").willReturn(aResponse().withFixedDelay((int) READ_TIMEOUT.toMillis() + 700)));

		assertThat(broker.cancel(regular("1"))).isEqualTo(new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER,
				"Order cannot be cancelled as it is already COMPLETE."));
		assertThat(broker.cancel(regular("2"))).isInstanceOf(SendResult.Unknown.class);
		assertThat(broker.cancel(regular("../orders"))).isInstanceOf(SendResult.Rejected.class);
		kite.verify(1, deleteRequestedFor(urlEqualTo("/orders/regular/2")));
	}

	// ---------------------------------------------------------------- lookups

	static final String BOOK = """
			{"status":"success","data":[
			 {"order_id":"100","status":"COMPLETE","tag":"ATFILLED00001","tags":["ATFILLED00001"],"average_price":1450.5,
			  "filled_quantity":10,"quantity":10,"status_message":null},
			 {"order_id":"101","status":"TRIGGER PENDING","tag":null,"tags":["ATSTOP0000001"],"average_price":0,
			  "filled_quantity":0,"quantity":10},
			 {"order_id":"102","status":"CANCELLED","tag":"ATPART0000001","average_price":1451,"filled_quantity":3,
			  "quantity":10,"status_message":"Cancelled by the exchange: IOC"},
			 {"order_id":"103","status":"REJECTED","tag":"ATREJECT00001","average_price":0,"filled_quantity":0,
			  "quantity":10,"status_message":"RMS:Margin Exceeds, Required:14500, Available:900"},
			 {"order_id":"104","status":"OPEN","tag":"ATREACHED0001","order_type":"SL","price":97,"trigger_price":98,
			  "average_price":0,"filled_quantity":0,"quantity":10}
			]}""";

	@Test
	void ordersAreFoundAgainByOurTag() {
		kite.stubFor(get("/orders").willReturn(okJson(BOOK)));

		assertThat(broker.findByTag(USER, "ATFILLED00001")).contains(new BrokerOrderReport("100", "ATFILLED00001",
				OrderStatus.FILLED, new BigDecimal("1450.5"), "COMPLETE", null, 10));
		assertThat(broker.findByTag(USER, "ATSTOP0000001")).hasValueSatisfying(r -> {
			assertThat(r.status()).isEqualTo(OrderStatus.OPEN);
			assertThat(r.tag()).isEqualTo("ATSTOP0000001");
			assertThat(r.fillPrice()).isNull();
		});
		assertThat(broker.findByTag(USER, "ATSTOP0000001").orElseThrow().triggered()).isFalse();
		assertThat(broker.findByTag(USER, "ATREACHED0001").orElseThrow().triggered()).isTrue(); // it waits at its limit now
		assertThat(broker.findByTag(USER, "ATPART0000001")).hasValueSatisfying(r -> {
			assertThat(r.status()).isEqualTo(OrderStatus.CANCELLED);
			assertThat(r.isPartialFill(10)).isTrue();
		});
		assertThat(broker.findByTag(USER, "ATREJECT00001")).hasValueSatisfying(r -> assertThat(r.message())
				.isEqualTo("RMS:Margin Exceeds, Required:14500, Available:900"));
		assertThat(broker.findByTag(USER, "ATNEVERSENT01")).isEmpty();
		assertThat(broker.orderBook(USER)).hasSize(5);
	}

	@Test
	void aFailedLookupThrowsSoItIsTriedAgain() {
		kite.stubFor(get("/orders").willReturn(aResponse().withStatus(403)
				.withBody(error("TokenException", "Token expired"))));
		assertThatThrownBy(() -> broker.findByTag(USER, "ATFILLED00001")).isInstanceOf(BrokerReadException.class)
				.hasMessageContaining("TokenException");

		kite.stubFor(get("/orders").willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
		assertThatThrownBy(() -> broker.findByTag(USER, "ATFILLED00001")).isInstanceOf(BrokerReadException.class);

		kite.stubFor(get("/orders").willReturn(okJson("{\"status\":\"success\",\"data\":{}}")));
		assertThatThrownBy(() -> broker.findByTag(USER, "ATFILLED00001")).isInstanceOf(BrokerReadException.class);
	}

	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource({
			"COMPLETE, FILLED", "CANCELLED, CANCELLED", "CANCELLED AMO, CANCELLED", "REJECTED, REJECTED",
			"OPEN, OPEN", "TRIGGER PENDING, OPEN", "PUT ORDER REQ RECEIVED, OPEN", "VALIDATION PENDING, OPEN",
			"OPEN PENDING, OPEN", "MODIFY VALIDATION PENDING, OPEN", "MODIFY PENDING, OPEN", "CANCEL PENDING, OPEN",
			"AMO REQ RECEIVED, OPEN", "complete, FILLED", "SOMETHING NEW, OPEN" })
	void kiteStatusesMapToOurs(String kite, OrderStatus ours) {
		assertThat(ZerodhaOrders.status(kite)).isEqualTo(ours);
	}

	@Test
	void theAccessTokenNeverAppearsInText() {
		assertThat(SESSION.toString()).doesNotContain("kite_access_token");
	}
}
