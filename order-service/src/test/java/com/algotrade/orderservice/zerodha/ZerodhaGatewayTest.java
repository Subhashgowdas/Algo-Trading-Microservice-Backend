package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.http.BrokerRequest;
import com.algotrade.orderservice.broker.http.ExecutionGatewayProperties;
import com.algotrade.orderservice.broker.http.GatewayRoute;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.OrderType;

/** Orders through the execution gateway: what each of its answers means, and when the standby is asked. */
class ZerodhaGatewayTest {

	static final String KEY = "test-service-key-0123456789abcdefghijklmnop";
	static final String PATH = "/internal/v1/brokers/ZERODHA/orders/regular";
	static final Duration READ_TIMEOUT = Duration.ofMillis(800);
	static WireMockServer active;
	static WireMockServer standby;

	ZerodhaOrders orders;

	@BeforeAll
	static void start() {
		active = new WireMockServer(wireMockConfig().dynamicPort());
		standby = new WireMockServer(wireMockConfig().dynamicPort());
		active.start();
		standby.start();
		// The first request to a fresh WireMock is slow; take it here, not in a test.
		for (WireMockServer server : new WireMockServer[] { active, standby }) {
			gateway(Duration.ofSeconds(10), server.baseUrl()).call(1, BrokerRequest.get("/warm-up"));
		}
	}

	@AfterAll
	static void stop() {
		active.stop();
		standby.stop();
	}

	@BeforeEach
	void setUp() {
		active.resetAll();
		standby.resetAll();
		orders = through(active.baseUrl(), standby.baseUrl());
	}

	static GatewayRoute gateway(Duration readTimeout, String... urls) {
		return new GatewayRoute(new ExecutionGatewayProperties(Arrays.stream(urls).map(URI::create).toList(), KEY,
				Duration.ofSeconds(1), readTimeout), ZerodhaBroker.CODE, new KiteAnswers());
	}

	static ZerodhaOrders through(String... urls) {
		ZerodhaProperties properties = new ZerodhaProperties(true, URI.create("http://127.0.0.1:9"), "CNC", "-1",
				Duration.ofSeconds(1), READ_TIMEOUT);
		return new ZerodhaBroker(properties, gateway(READ_TIMEOUT, urls), TestBrokers.NO_PRICES, Clock.systemUTC()).orders();
	}

	static ResponseDefinitionBuilder answer(int status, String outcome, String body) {
		return aResponse().withStatus(status).withHeader("X-Broker-Call", outcome).withBody(body);
	}

	static ResponseDefinitionBuilder accepted(String orderId) {
		return answer(200, "ANSWERED", "{\"status\":\"success\",\"data\":{\"order_id\":\"" + orderId + "\"}}");
	}

	SendResult place() {
		return orders.place(ZerodhaContractTest.request(OrderType.MARKET, null, null));
	}

	@Test
	void theOrderGoesWithTheServiceKeyAndTheUserNeverAToken() {
		active.stubFor(post(PATH).willReturn(accepted("151220000000000")));

		assertThat(place()).isEqualTo(new SendResult.Accepted("151220000000000"));

		active.verify(1, postRequestedFor(urlEqualTo(PATH))
				.withHeader("X-Internal-Key", equalTo(KEY))
				.withHeader("X-User-Id", equalTo(Long.toString(ZerodhaContractTest.USER)))
				.withHeader("Authorization", absent())
				.withRequestBody(containing("tradingsymbol=INFY")));
		standby.verify(0, postRequestedFor(anyUrl()));
	}

	@Test
	void kitesOwnRefusalIsReadAsIfItCameStraightFromKite() {
		active.stubFor(post(PATH).willReturn(answer(400, "ANSWERED",
				ZerodhaContractTest.error("MarginException", "Insufficient funds"))));

		assertThat(place()).isEqualTo(new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, "Insufficient funds"));
		standby.verify(0, postRequestedFor(anyUrl()));
	}

	@Test
	void aGatewayThatIsDownHandsOverToTheStandby() {
		WireMockServer gone = new WireMockServer(wireMockConfig().dynamicPort());
		gone.start();
		orders = through(gone.baseUrl(), standby.baseUrl());
		gone.stop();
		standby.stubFor(post(PATH).willReturn(accepted("77")));

		assertThat(place()).isEqualTo(new SendResult.Accepted("77"));
		standby.verify(1, postRequestedFor(urlEqualTo(PATH)));
	}

	@Test
	void aGatewayThatSentNothingHandsOverToTheStandby() {
		active.stubFor(post(PATH).willReturn(answer(503, "NOT_SENT", "{\"detail\":\"Zerodha cannot be reached from here\"}")));
		standby.stubFor(post(PATH).willReturn(accepted("78")));

		assertThat(place()).isEqualTo(new SendResult.Accepted("78"));
	}

	@Test
	void nothingThatMayHaveBeenActedOnIsSentTwice() {
		standby.stubFor(post(PATH).willReturn(accepted("79")));

		active.stubFor(post(PATH).willReturn(accepted("1").withFixedDelay((int) READ_TIMEOUT.toMillis() + 700)));
		assertThat(place()).as("the gateway is slow").isInstanceOf(SendResult.Unknown.class);

		active.stubFor(post(PATH).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
		assertThat(place()).as("the connection drops").isInstanceOf(SendResult.Unknown.class);

		active.stubFor(post(PATH).willReturn(answer(504, "NO_ANSWER", "{\"detail\":\"Zerodha did not answer\"}")));
		assertThat(place()).as("Kite did not answer the gateway").isInstanceOf(SendResult.Unknown.class);

		active.stubFor(post(PATH).willReturn(aResponse().withStatus(500)));
		assertThat(place()).as("the gateway broke").isInstanceOf(SendResult.Unknown.class);

		standby.verify(0, postRequestedFor(anyUrl()));
	}

	@Test
	void aLoginOrALimitIsTheSameAtEitherGateway() {
		active.stubFor(post(PATH).willReturn(answer(409, "NOT_SENT", "{\"detail\":\"Not logged in\"}")));
		assertThat(((SendResult.Rejected) place()).category()).isEqualTo(ErrorCategory.SESSION_EXPIRED);

		active.stubFor(post(PATH).willReturn(answer(429, "NOT_SENT", "{\"detail\":\"Too many orders\"}")));
		assertThat(((SendResult.Rejected) place()).category()).isEqualTo(ErrorCategory.RATE_LIMITED);

		standby.verify(0, postRequestedFor(anyUrl()));
	}

	@Test
	void withEveryGatewayOutTheOrderIsRefusedNotUnknown() {
		active.stubFor(post(PATH).willReturn(aResponse().withStatus(401).withBody("{\"detail\":\"A valid service key is required\"}")));
		standby.stubFor(post(PATH).willReturn(answer(503, "NOT_SENT", "{\"detail\":\"broker-service cannot be reached\"}")));

		SendResult.Rejected refused = (SendResult.Rejected) place();
		assertThat(refused.category()).isEqualTo(ErrorCategory.BROKER_DOWN);
		assertThat(refused.message()).contains("Not sent").contains("broker-service cannot be reached");
	}
}
