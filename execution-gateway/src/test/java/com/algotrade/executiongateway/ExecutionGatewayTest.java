package com.algotrade.executiongateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The whole gateway over real HTTP, between a caller, a simulated Kite or Fyers and a simulated broker-service. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExecutionGatewayTest {

	static final String KEY = "test-service-key-0123456789abcdefghijklmnop";
	static final String ZERODHA = "/internal/v1/brokers/ZERODHA";
	static final String FYERS = "/internal/v1/brokers/FYERS";
	static final String FORM = "tradingsymbol=M%26M&exchange=NSE&quantity=1";
	static final String SUCCESS = "{\"status\":\"success\",\"data\":{\"order_id\":\"151220000000000\"}}";
	/** Each test is another user: another login, another order rate. */
	static final AtomicLong USERS = new AtomicLong(100);
	static final WireMockServer kite = started();
	static final WireMockServer fyers = started();
	static final WireMockServer brokerService = started();

	@LocalServerPort
	int port;
	final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
	final long user = USERS.incrementAndGet();

	static WireMockServer started() {
		WireMockServer server = new WireMockServer(wireMockConfig().dynamicPort());
		server.start();
		return server;
	}

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		registry.add("app.gateway.brokers.ZERODHA.base-url", kite::baseUrl);
		registry.add("app.gateway.brokers.ZERODHA.read-timeout", () -> "2s");
		registry.add("app.gateway.brokers.ZERODHA.max-wait", () -> "0ms");
		registry.add("app.gateway.brokers.FYERS.base-url", fyers::baseUrl);
		registry.add("app.broker-service.url", brokerService::baseUrl);
		registry.add("app.broker-service.internal-api-key", () -> KEY);
		registry.add("app.internal.api-key", () -> KEY);
	}

	@AfterAll
	static void stop() {
		kite.stop();
		fyers.stop();
		brokerService.stop();
	}

	@BeforeEach
	void setUp() {
		kite.resetAll();
		brokerService.resetAll();
		brokerService.stubFor(get(urlPathMatching("/internal/v1/broker-sessions/ZERODHA/users/.*"))
				.willReturn(okJson("{\"apiKey\":\"kite_api_key\",\"accessToken\":\"kite_access_token\"}")));
		brokerService.stubFor(get(urlPathMatching("/internal/v1/broker-sessions/FYERS/users/.*"))
				.willReturn(okJson("{\"apiKey\":\"APPID-200\",\"accessToken\":\"fyers_token\"}")));
		kite.stubFor(any(anyUrl()).willReturn(okJson(SUCCESS)));
		fyers.resetAll();
		fyers.stubFor(any(anyUrl()).willReturn(okJson("{\"s\":\"ok\",\"code\":1101,\"id\":\"808058117761\"}")));
	}

	HttpResponse<String> call(String method, String path, String contentType, String body, String key) {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
				.header("X-User-Id", Long.toString(user));
		if (contentType != null) {
			request.header("Content-Type", contentType);
		}
		if (key != null) {
			request.header("X-Internal-Key", key);
		}
		try {
			return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	HttpResponse<String> place() {
		return call("POST", ZERODHA + "/orders/regular", "application/x-www-form-urlencoded", FORM, KEY);
	}

	static String outcome(HttpResponse<String> response) {
		return response.headers().firstValue("X-Broker-Call").orElse(null);
	}

	@Test
	void anOrderGoesToKiteAsItCameWithTheUsersSessionAndTheAnswerComesBackUnchanged() {
		HttpResponse<String> response = place();

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(outcome(response)).isEqualTo("ANSWERED");
		assertThat(response.body()).isEqualTo(SUCCESS);
		kite.verify(1, postRequestedFor(urlEqualTo("/orders/regular"))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token"))
				.withHeader("X-Kite-Version", equalTo("3"))
				.withHeader("X-Internal-Key", absent())
				.withRequestBody(equalTo(FORM)));
	}

	@Test
	void aPutFormAndAJsonBodyWithAQueryPassWhole() {
		call("PUT", ZERODHA + "/orders/regular/151220000000000", "application/x-www-form-urlencoded", "price=10.5", KEY);
		call("POST", ZERODHA + "/margins/basket?consider_positions=true&mode=compact", "application/json", "[{\"a\":1}]", KEY);

		kite.verify(putRequestedFor(urlEqualTo("/orders/regular/151220000000000")).withRequestBody(equalTo("price=10.5")));
		kite.verify(postRequestedFor(urlEqualTo("/margins/basket?consider_positions=true&mode=compact"))
				.withRequestBody(equalTo("[{\"a\":1}]")));
	}

	@Test
	void aFyersOrderIsPlacedChangedAndCancelledWithTheUsersFyersLogin() {
		String order = "{\"symbol\":\"NSE:INFY-EQ\",\"qty\":1}";
		String change = "{\"id\":\"808058117761\",\"qty\":2}";
		String gtt = "{\"id\":\"25012900000001\"}";

		assertThat(outcome(call("POST", FYERS + "/orders/sync", "application/json", order, KEY))).isEqualTo("ANSWERED");
		call("PATCH", FYERS + "/orders/sync", "application/json", change, KEY);
		call("DELETE", FYERS + "/orders/808058117761/sync", null, null, KEY);
		call("DELETE", FYERS + "/gtt/orders/sync", "application/json", gtt, KEY);

		fyers.verify(1, postRequestedFor(urlEqualTo("/orders/sync")).withHeader("Authorization", equalTo("APPID-200:fyers_token"))
				.withHeader("X-Internal-Key", absent()).withRequestBody(equalTo(order)));
		fyers.verify(1, patchRequestedFor(urlEqualTo("/orders/sync")).withRequestBody(equalTo(change)));
		fyers.verify(1, deleteRequestedFor(urlEqualTo("/orders/808058117761/sync")));
		fyers.verify(1, deleteRequestedFor(urlEqualTo("/gtt/orders/sync")).withRequestBody(equalTo(gtt)));
		kite.verify(0, anyRequestedFor(anyUrl()));
	}

	@Test
	void whatAlgoTradeNeverAsksOfFyersDoesNotPass() {
		for (String path : List.of("/killswitch/activate", "/orders/async", "/profile", "/positions/x")) {
			assertThat(outcome(call("POST", FYERS + path, "application/json", "{}", KEY))).as(path).isEqualTo("NOT_SENT");
		}
		fyers.verify(0, anyRequestedFor(anyUrl()));
	}

	@Test
	void kitesRefusalIsAnAnswer() {
		String refusal = "{\"status\":\"error\",\"message\":\"Insufficient funds\",\"error_type\":\"MarginException\"}";
		kite.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(400).withHeader("Content-Type", "application/json")
				.withBody(refusal)));

		HttpResponse<String> response = place();
		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(outcome(response)).isEqualTo("ANSWERED");
		assertThat(response.body()).isEqualTo(refusal);
	}

	@ParameterizedTest
	@CsvSource({ "POST,/orders/co", "DELETE,/session/token", "GET,/user/profile", "GET,/orders/../session/token",
			"POST,/orders/regular/1", "PUT,/portfolio/holdings", "GET,/orders%2F1" })
	void onlyTheListedCallsPass(String method, String path) {
		HttpResponse<String> response = call(method, ZERODHA + path, null, null, KEY);

		assertThat(response.statusCode()).isBetween(400, 499);
		kite.verify(0, anyRequestedFor(anyUrl()));
	}

	@Test
	void anUnknownBrokerIsNotSent() {
		HttpResponse<String> response = call("GET", "/internal/v1/brokers/UPSTOX/orders", null, null, KEY);
		assertThat(response.statusCode()).isEqualTo(403);
		assertThat(outcome(response)).isEqualTo("NOT_SENT");
	}

	@Test
	void withoutTheServiceKeyNothingPasses() {
		assertThat(call("GET", ZERODHA + "/orders", null, null, null).statusCode()).isEqualTo(401);
		assertThat(call("GET", ZERODHA + "/orders", null, null, KEY + "x").statusCode()).isEqualTo(401);
		kite.verify(0, anyRequestedFor(anyUrl()));
	}

	@Test
	void withoutALoginTodayNothingIsSent() {
		brokerService.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(404)));

		HttpResponse<String> response = place();
		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(outcome(response)).isEqualTo("NOT_SENT");
		kite.verify(0, anyRequestedFor(anyUrl()));
	}

	@Test
	void withBrokerServiceDownNothingIsSentAndTheOtherGatewayMayBeAsked() {
		brokerService.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(500)));

		HttpResponse<String> response = place();
		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(outcome(response)).isEqualTo("NOT_SENT");
		kite.verify(0, anyRequestedFor(anyUrl()));
	}

	@Test
	void aSlowOrDroppedAnswerIsUnknownAndNeverRepeated() {
		kite.stubFor(any(anyUrl()).willReturn(okJson(SUCCESS).withFixedDelay(3_000)));
		HttpResponse<String> slow = place();
		assertThat(slow.statusCode()).isEqualTo(504);
		assertThat(outcome(slow)).isEqualTo("NO_ANSWER");
		kite.verify(1, postRequestedFor(anyUrl()));

		kite.resetAll();
		kite.stubFor(any(anyUrl()).willReturn(aResponse().withFault(Fault.EMPTY_RESPONSE)));
		assertThat(outcome(place())).isEqualTo("NO_ANSWER");
		kite.verify(1, postRequestedFor(anyUrl()));
	}

	@Test
	void ordersPastTheBrokersRateAreNotSent() {
		List<HttpResponse<String>> answers = IntStream.range(0, 25).parallel().mapToObj(i -> place()).toList();

		long sent = answers.stream().filter(r -> "ANSWERED".equals(outcome(r))).count();
		assertThat(answers).anySatisfy(r -> {
			assertThat(r.statusCode()).isEqualTo(429);
			assertThat(outcome(r)).isEqualTo("NOT_SENT");
		});
		kite.verify((int) sent, postRequestedFor(anyUrl()));
	}

	@Test
	void aSessionKiteRefusesIsAskedForAgain() {
		kite.stubFor(any(anyUrl()).willReturn(aResponse().withStatus(403)
				.withBody("{\"status\":\"error\",\"error_type\":\"TokenException\"}")));
		place();
		place();

		brokerService.verify(2, getRequestedFor(urlEqualTo("/internal/v1/broker-sessions/ZERODHA/users/" + user))
				.withHeader("X-Internal-Key", equalTo(KEY)));
	}
}
