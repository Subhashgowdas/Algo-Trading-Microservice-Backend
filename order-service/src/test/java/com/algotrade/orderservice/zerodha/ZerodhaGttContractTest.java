package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.WireMockServer;

import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * GTTs at Kite: POST /gtt/triggers with {@code type}, {@code condition} and {@code orders} (JSON in
 * form fields), PUT and DELETE /gtt/triggers/:id, GET one or the list; the answers, and how a GTT
 * that fired, ended or was refused reads.
 */
class ZerodhaGttContractTest {

	static final long USER = 7;

	static WireMockServer kite;
	Optional<BrokerSession> session = Optional.of(ZerodhaContractTest.SESSION);
	GttOrders broker;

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
		kite.stubFor(post(urlEqualTo("/gtt/triggers"))
				.willReturn(okJson("{\"status\":\"success\",\"data\":{\"trigger_id\":123}}")));
		kite.stubFor(put(anyUrl()).willReturn(okJson("{\"status\":\"success\",\"data\":{\"trigger_id\":123}}")));
		kite.stubFor(delete(anyUrl()).willReturn(okJson("{\"status\":\"success\",\"data\":{\"trigger_id\":123}}")));
		broker = ZerodhaContractTest.broker(kite, () -> session).broker().gtt().orElseThrow();
	}

	static GttRequest.Leg leg(String trigger, OrderSide side, String limit) {
		return new GttRequest.Leg(new BigDecimal(trigger), side, 10, Product.CNC, new BigDecimal(limit));
	}

	static GttRequest entry() {
		return new GttRequest(USER, "NSE:INFY", new BigDecimal("1510.5"), List.of(leg("1450", OrderSide.BUY, "1450")));
	}

	static GttRequest oco() {
		return new GttRequest(USER, "NSE:INFY", new BigDecimal("1500"),
				List.of(leg("1470", OrderSide.SELL, "1455.3"), leg("1560", OrderSide.SELL, "1560")));
	}

	@Test
	void aSingleTriggerGoesWithItsConditionAndLimitOrder() {
		assertThat(broker.placeGtt(entry())).isEqualTo(new SendResult.Accepted("123"));

		kite.verify(1, postRequestedFor(urlEqualTo("/gtt/triggers"))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token"))
				.withFormParam("type", equalTo("single"))
				.withFormParam("condition", equalToJson("""
						{"exchange":"NSE","tradingsymbol":"INFY","trigger_values":[1450],"last_price":1510.5}"""))
				.withFormParam("orders", equalToJson("""
						[{"exchange":"NSE","tradingsymbol":"INFY","transaction_type":"BUY","quantity":10,
						  "order_type":"LIMIT","product":"CNC","price":1450}]""")));
	}

	@Test
	void aTwoLegGttCarriesBothTriggersInRisingOrder() {
		broker.placeGtt(oco());

		kite.verify(1, postRequestedFor(urlEqualTo("/gtt/triggers"))
				.withFormParam("type", equalTo("two-leg"))
				.withFormParam("condition", equalToJson("""
						{"exchange":"NSE","tradingsymbol":"INFY","trigger_values":[1470,1560],"last_price":1500}"""))
				.withFormParam("orders", equalToJson("""
						[{"exchange":"NSE","tradingsymbol":"INFY","transaction_type":"SELL","quantity":10,
						  "order_type":"LIMIT","product":"CNC","price":1455.3},
						 {"exchange":"NSE","tradingsymbol":"INFY","transaction_type":"SELL","quantity":10,
						  "order_type":"LIMIT","product":"CNC","price":1560}]""")));
	}

	@Test
	void aChangeSendsTheWholeGttAgainAndADeleteItsId() {
		assertThat(broker.modifyGtt("123", oco())).isEqualTo(new SendResult.Accepted("123"));
		assertThat(broker.deleteGtt(USER, "123")).isEqualTo(new SendResult.Accepted("123"));

		kite.verify(1, putRequestedFor(urlEqualTo("/gtt/triggers/123")).withFormParam("type", equalTo("two-leg")));
		kite.verify(1, deleteRequestedFor(urlEqualTo("/gtt/triggers/123")));
	}

	@Test
	void whatKiteWouldRefuseIsNeverSent() {
		GttRequest mis = new GttRequest(USER, "NSE:INFY", BigDecimal.TEN,
				List.of(new GttRequest.Leg(BigDecimal.ONE, OrderSide.BUY, 1, Product.MIS, BigDecimal.ONE)));
		assertThat(broker.placeGtt(mis)).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.message()).contains("MIS"));
		assertThat(broker.placeGtt(new GttRequest(USER, "NSE:../x", BigDecimal.TEN, List.of(leg("1", OrderSide.BUY, "1")))))
				.isInstanceOf(SendResult.Rejected.class);
		assertThat(broker.modifyGtt("../1", oco())).isInstanceOf(SendResult.Rejected.class);
		assertThat(broker.deleteGtt(USER, "abc")).isInstanceOf(SendResult.Rejected.class);
		session = Optional.empty();
		assertThat(broker.placeGtt(entry())).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.category()).isEqualTo(ErrorCategory.SESSION_EXPIRED));
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void anAnswerThatCannotBeTrustedIsUnknownAndARefusalIsRejected() {
		kite.stubFor(post(urlEqualTo("/gtt/triggers")).willReturn(aResponse().withStatus(503)
				.withHeader("Content-Type", "application/json")
				.withBody(ZerodhaContractTest.error("NetworkException", "Gateway timed out"))));
		assertThat(broker.placeGtt(entry())).isInstanceOf(SendResult.Unknown.class);

		kite.stubFor(post(urlEqualTo("/gtt/triggers")).willReturn(aResponse().withStatus(400)
				.withHeader("Content-Type", "application/json")
				.withBody(ZerodhaContractTest.error("InputException", "Trigger price too close to the last price"))));
		assertThat(broker.placeGtt(entry())).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.message()).contains("too close"));

		kite.stubFor(post(urlEqualTo("/gtt/triggers")).willReturn(aResponse().withStatus(429)
				.withHeader("Content-Type", "application/json")
				.withBody(ZerodhaContractTest.error("NetworkException", "Too many requests"))));
		assertThat(broker.placeGtt(entry())).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.category()).isEqualTo(ErrorCategory.RATE_LIMITED));
	}

	// ---------------------------------------------------------------- reading

	static String gtt(String status, String orders) {
		return """
				{"id":123,"status":"%s","created_at":"2026-12-21 10:15:00",
				 "condition":{"exchange":"NSE","tradingsymbol":"INFY","trigger_values":[1470,1560],"last_price":1500},
				 "orders":%s}""".formatted(status, orders);
	}

	static final String LEGS = """
			[{"exchange":"NSE","tradingsymbol":"INFY","transaction_type":"SELL","quantity":10,"order_type":"LIMIT",
			  "product":"CNC","price":1455.3,"result":%s},
			 {"exchange":"NSE","tradingsymbol":"INFY","transaction_type":"SELL","quantity":10,"order_type":"LIMIT",
			  "product":"CNC","price":1560,"result":%s}]""";

	@Test
	void aFiredLegCarriesTheOrderItPlaced() {
		kite.stubFor(get(urlEqualTo("/gtt/triggers/123")).willReturn(okJson("{\"status\":\"success\",\"data\":"
				+ gtt("triggered", LEGS.formatted("""
						{"order_result":{"status":"success","order_id":"151220000000123","rejection_reason":""}}""",
						"null")) + "}")));

		GttReport report = broker.findGtt(USER, "123").orElseThrow();

		assertThat(report.status()).isEqualTo(GttReport.Status.TRIGGERED);
		assertThat(report.legs()).hasSize(2);
		assertThat(report.legs().get(0).fired()).isTrue();
		assertThat(report.legs().get(0).orderId()).isEqualTo("151220000000123");
		assertThat(report.legs().get(0).orderRefused()).isFalse();
		assertThat(report.legs().get(0).trigger()).isEqualByComparingTo("1470");
		assertThat(report.legs().get(0).limit()).isEqualByComparingTo("1455.3");
		assertThat(report.legs().get(1).fired()).isFalse();
	}

	@Test
	void aFiredLegWhoseOrderFailedIsRefused() {
		kite.stubFor(get(urlEqualTo("/gtt/triggers/123")).willReturn(okJson("{\"status\":\"success\",\"data\":"
				+ gtt("triggered", LEGS.formatted("null", """
						{"order_result":{"status":"failed","order_id":"","rejection_reason":"Insufficient holdings"}}"""))
				+ "}")));

		GttReport.Leg leg = broker.findGtt(USER, "123").orElseThrow().legs().get(1);

		assertThat(leg.fired()).isTrue();
		assertThat(leg.orderRefused()).isTrue();
		assertThat(leg.orderId()).isNull();
		assertThat(leg.reason()).isEqualTo("Insufficient holdings");
	}

	@Test
	void everyOtherStatusHasEnded() {
		for (String status : List.of("disabled", "expired", "cancelled", "rejected", "deleted")) {
			kite.stubFor(get(urlEqualTo("/gtt/triggers/123")).willReturn(okJson("{\"status\":\"success\",\"data\":"
					+ gtt(status, LEGS.formatted("null", "null")) + "}")));
			GttReport report = broker.findGtt(USER, "123").orElseThrow();
			assertThat(report.status()).as(status).isEqualTo(GttReport.Status.ENDED);
			assertThat(report.brokerStatus()).isEqualTo(status);
		}
	}

	@Test
	void aGttKiteDoesNotHaveIsEmptyAndAnUnreachableKiteThrows() {
		kite.stubFor(get(urlEqualTo("/gtt/triggers/123")).willReturn(aResponse().withStatus(404)
				.withHeader("Content-Type", "application/json")
				.withBody(ZerodhaContractTest.error("InputException", "Invalid trigger id"))));
		assertThat(broker.findGtt(USER, "123")).isEmpty();

		kite.stubFor(get(urlEqualTo("/gtt/triggers/123")).willReturn(aResponse().withStatus(502)));
		assertThatThrownBy(() -> broker.findGtt(USER, "123")).isInstanceOf(RuntimeException.class);
	}

	@Test
	void aGttWithNoAnswerIsFoundInTheListByWhatItIs() {
		String mine = gtt("active", LEGS.formatted("null", "null"));
		String older = mine.replace("\"id\":123", "\"id\":99").replace("2026-12-21 10:15:00", "2026-12-20 10:15:00");
		String otherPrice = mine.replace("\"id\":123", "\"id\":124").replace("1455.3", "1455");
		String done = mine.replace("\"id\":123", "\"id\":125").replace("\"active\"", "\"triggered\"");
		kite.stubFor(get(urlEqualTo("/gtt/triggers")).willReturn(okJson("{\"status\":\"success\",\"data\":["
				+ older + "," + otherPrice + "," + done + "," + mine + "]}")));

		Instant sent = Instant.parse("2026-12-21T04:45:00Z"); // 10:15 IST

		assertThat(broker.findLike(oco(), sent)).map(GttReport::gttId).contains("123");
		assertThat(broker.findLike(entry(), sent)).isEmpty();
	}
}
