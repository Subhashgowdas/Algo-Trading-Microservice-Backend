package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.WireMockServer;

import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Changing an order at Kite: PUT /orders/:variety/:order_id with its type, quantity and new price
 * or trigger; what each answer means; and the order book's prices, from which a change is confirmed.
 */
class ZerodhaModifyContractTest {

	static final long USER = 7;
	static final String ID = "151220000000000";
	static final String OK = "{\"status\":\"success\",\"data\":{\"order_id\":\"" + ID + "\"}}";

	static WireMockServer kite;
	Optional<BrokerSession> session = Optional.of(ZerodhaContractTest.SESSION);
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
		kite.stubFor(put(anyUrl()).willReturn(okJson(OK)));
		broker = ZerodhaContractTest.broker(kite, () -> session).orders();
	}

	static ModifyRequest change(Variety variety, String status, OrderType type, String limit, String trigger) {
		return new ModifyRequest(USER, ID, variety, status, type, 75, limit == null ? null : new BigDecimal(limit),
				trigger == null ? null : new BigDecimal(trigger));
	}

	@Test
	void aStopGetsItsNewTrigger() {
		assertThat(broker.modify(change(Variety.REGULAR, "TRIGGER PENDING", OrderType.SL_M, null, "24150.00")))
				.isEqualTo(new SendResult.Accepted(ID));

		kite.verify(1, putRequestedFor(urlEqualTo("/orders/regular/" + ID))
				.withHeader("Authorization", equalTo("token kite_api_key:kite_access_token"))
				.withFormParam("order_type", equalTo("SL-M"))
				.withFormParam("quantity", equalTo("75"))
				.withFormParam("trigger_price", equalTo("24150"))
				.withFormParam("price", absent()));
	}

	@Test
	void aLimitGetsItsNewPriceAndAStopLossLimitBoth() {
		broker.modify(change(Variety.REGULAR, "OPEN", OrderType.LIMIT, "1501.5", null));
		broker.modify(change(Variety.REGULAR, "TRIGGER PENDING", OrderType.SL, "1480", "1481"));

		kite.verify(putRequestedFor(urlEqualTo("/orders/regular/" + ID)).withFormParam("order_type", equalTo("LIMIT"))
				.withFormParam("price", equalTo("1501.5")).withFormParam("trigger_price", absent()));
		kite.verify(putRequestedFor(urlEqualTo("/orders/regular/" + ID)).withFormParam("order_type", equalTo("SL"))
				.withFormParam("price", equalTo("1480")).withFormParam("trigger_price", equalTo("1481")));
	}

	@ParameterizedTest(name = "{0} ({1}) at {2}")
	@CsvSource(nullValues = "null", value = {
			"AMO, AMO REQ RECEIVED, /orders/amo/",
			"AMO, null,             /orders/amo/",
			"AMO, OPEN,             /orders/regular/" })
	void anOrderIsChangedUnderItsVariety(Variety variety, String status, String path) {
		broker.modify(change(variety, status, OrderType.LIMIT, "1500", null));

		kite.verify(1, putRequestedFor(urlEqualTo(path + ID)));
	}

	@Test
	void whatCannotBeChangedIsNeverSent() {
		assertThat(broker.modify(change(Variety.ICEBERG, "OPEN", OrderType.LIMIT, "1500", null)))
				.isInstanceOfSatisfying(SendResult.Rejected.class, r -> assertThat(r.message()).contains("cancelling"));
		assertThat(broker.modify(change(Variety.REGULAR, "OPEN", OrderType.SL_M, null, null)))
				.isInstanceOf(SendResult.Rejected.class);
		assertThat(broker.modify(new ModifyRequest(USER, "../orders", Variety.REGULAR, "OPEN", OrderType.LIMIT, 1,
				BigDecimal.TEN, null))).isInstanceOf(SendResult.Rejected.class);
		session = Optional.empty();
		assertThat(broker.modify(change(Variety.REGULAR, "OPEN", OrderType.LIMIT, "1500", null)))
				.isInstanceOfSatisfying(SendResult.Rejected.class,
						r -> assertThat(r.category()).isEqualTo(ErrorCategory.SESSION_EXPIRED));
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void kitesAnswersMeanWhatTheyMeanForAPlacementAndNothingIsRetried() {
		kite.stubFor(put(urlEqualTo("/orders/regular/1")).willReturn(aResponse().withStatus(400).withHeader("Content-Type",
				"application/json").withBody(ZerodhaContractTest.error("OrderException",
						"Maximum allowed order modifications exceeded."))));
		kite.stubFor(put(urlEqualTo("/orders/regular/2")).willReturn(aResponse().withStatus(429).withHeader("Content-Type",
				"application/json").withBody(ZerodhaContractTest.error("NetworkException", "Too many requests"))));
		kite.stubFor(put(urlEqualTo("/orders/regular/3")).willReturn(aResponse().withStatus(504)));

		assertThat(broker.modify(new ModifyRequest(USER, "1", Variety.REGULAR, "OPEN", OrderType.LIMIT, 1, BigDecimal.TEN,
				null))).isEqualTo(new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER,
						"Maximum allowed order modifications exceeded."));
		assertThat(broker.modify(new ModifyRequest(USER, "2", Variety.REGULAR, "OPEN", OrderType.LIMIT, 1, BigDecimal.TEN,
				null))).isInstanceOfSatisfying(SendResult.Rejected.class,
						r -> assertThat(r.category()).isEqualTo(ErrorCategory.RATE_LIMITED));
		assertThat(broker.modify(new ModifyRequest(USER, "3", Variety.REGULAR, "OPEN", OrderType.LIMIT, 1, BigDecimal.TEN,
				null))).isInstanceOf(SendResult.Unknown.class);
		kite.verify(1, putRequestedFor(urlEqualTo("/orders/regular/3")));
	}

	@Test
	void theOrderBookGivesEachOrdersPriceAndTrigger() {
		kite.stubFor(get("/orders").willReturn(okJson("""
				{"status":"success","data":[
				 {"order_id":"100","status":"TRIGGER PENDING","tag":"ATSTOP0000001","price":0,"trigger_price":24150,
				  "average_price":0,"filled_quantity":0,"quantity":75},
				 {"order_id":"101","status":"OPEN","tag":"ATTARGET00001","price":1501.5,"trigger_price":0,
				  "average_price":0,"filled_quantity":0,"quantity":10}
				]}""")));

		assertThat(broker.findByTag(USER, "ATSTOP0000001")).hasValueSatisfying(r -> {
			assertThat(r.limitPrice()).isNull();
			assertThat(r.triggerPrice()).isEqualByComparingTo("24150");
		});
		assertThat(broker.findByTag(USER, "ATTARGET00001")).hasValueSatisfying(r -> {
			assertThat(r.limitPrice()).isEqualByComparingTo("1501.5");
			assertThat(r.triggerPrice()).isNull();
		});
	}
}
