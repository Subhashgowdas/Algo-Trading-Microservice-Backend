package com.algotrade.orderservice.fyers;

import static com.algotrade.orderservice.fyers.FyersApi.USER;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.algotrade.orderservice.broker.model.GttReport;
import com.algotrade.orderservice.broker.model.GttReport.Status;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.GttRequest.Leg;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.GttOrders;
import com.algotrade.orderservice.trading.OrderSide;

/** Fyers's GTTs: the legs in its order, and what became of one, never guessed. */
class FyersGttTest {

	static final String SYNC = "/gtt/orders/sync";
	/** 02-Dec-2026 12:00 in India. */
	static final long MADE = Instant.parse("2026-12-02T06:30:00Z").getEpochSecond();
	static FyersApi api;

	GttOrders gtt;

	@BeforeAll
	static void start() {
		api = new FyersApi();
	}

	@AfterAll
	static void stop() {
		api.server.stop();
	}

	@BeforeEach
	void setUp() {
		api.reset();
		gtt = api.broker(Clock.systemUTC()).gtt().orElseThrow();
	}

	static Leg leg(String trigger, String limit, OrderSide side, Product product) {
		return new Leg(new BigDecimal(trigger), side, 10, product, new BigDecimal(limit));
	}

	/** A held share's stop at 1400 (limit 1386) and target at 1600. */
	static GttRequest protect() {
		return new GttRequest(USER, "NSE:INFY", new BigDecimal("1500"), List.of(
				leg("1400", "1386", OrderSide.SELL, Product.CNC), leg("1600", "1600", OrderSide.SELL, Product.CNC)));
	}

	static GttRequest entry() {
		return new GttRequest(USER, "NSE:INFY", new BigDecimal("1500"),
				List.of(leg("1450", "1450", OrderSide.BUY, Product.CNC)));
	}

	static String listedOco(int status) {
		return """
				{"id":"25012900000001","exchange":10,"segment":10,"symbol":"NSE:INFY-EQ","tran_side":-1,"product_type":"CNC",
				 "ord_status":%d,"gtt_oco_ind":2,"qty":10,"qty2":10,"price_limit":1600,"price_trigger":1600,"price2_limit":1386,
				 "price2_trigger":1400,"create_time_epoch":%d}""".formatted(status, MADE);
	}

	static String placed(String id, String tag, String limit, String time) {
		return """
				{"id":"%s","symbol":"NSE:INFY-EQ","segment":10,"side":-1,"productType":"CNC","qty":10,"limitPrice":%s,
				 "status":6,"type":1,"orderTag":"%s","orderDateTime":"%s"}""".formatted(id, limit, tag, time);
	}

	// ---------------------------------------------------------------- sending

	@Test
	void theUpperTriggerIsFyersFirstLeg() {
		api.on("POST", SYNC, FyersApi.done(1101, "25012900000001"));

		assertThat(gtt.placeGtt(protect())).isEqualTo(new SendResult.Accepted("25012900000001"));
		api.server.verify(1, postRequestedFor(urlEqualTo(SYNC)).withRequestBody(equalToJson("""
				{"side":-1,"symbol":"NSE:INFY-EQ","productType":"CNC","orderTag":"ALGOTRADE","orderInfo":{
				 "leg1":{"price":1600,"triggerPrice":1600,"qty":10,"type":1},
				 "leg2":{"price":1386,"triggerPrice":1400,"qty":10,"type":1}}}""")));
	}

	@Test
	void anEntryHasOneLeg() {
		api.on("POST", SYNC, FyersApi.done(201, ""));

		assertThat(gtt.placeGtt(entry())).as("in transit").isInstanceOf(SendResult.Unknown.class);
		api.server.verify(1, postRequestedFor(urlEqualTo(SYNC)).withRequestBody(equalToJson("""
				{"side":1,"symbol":"NSE:INFY-EQ","productType":"CNC","orderTag":"ALGOTRADE","orderInfo":{
				 "leg1":{"price":1450,"triggerPrice":1450,"qty":10,"type":1}}}""")));
	}

	@Test
	void changingAndDeletingNameTheGtt() {
		api.on("PATCH", SYNC, FyersApi.done(1101, "25012900000001"));
		api.on("DELETE", SYNC, FyersApi.done(1103, "25012900000001"));

		assertThat(gtt.modifyGtt("25012900000001", protect())).isInstanceOf(SendResult.Accepted.class);
		assertThat(gtt.deleteGtt(USER, "25012900000001")).isInstanceOf(SendResult.Accepted.class);

		api.server.verify(1, patchRequestedFor(urlEqualTo(SYNC)).withRequestBody(equalToJson("""
				{"id":"25012900000001","orderInfo":{"leg1":{"price":1600,"triggerPrice":1600,"qty":10,"type":1},
				 "leg2":{"price":1386,"triggerPrice":1400,"qty":10,"type":1}}}""")));
		api.server.verify(1, deleteRequestedFor(urlEqualTo(SYNC))
				.withRequestBody(equalToJson("{\"id\":\"25012900000001\"}")));
	}

	@Test
	void whatAFyersGttCannotHoldIsNotSent() {
		GttRequest intraday = new GttRequest(USER, "NSE:INFY", new BigDecimal("1500"),
				List.of(leg("1450", "1450", OrderSide.BUY, Product.MIS)));
		GttRequest twoSides = new GttRequest(USER, "NSE:INFY", new BigDecimal("1500"), List.of(
				leg("1400", "1386", OrderSide.SELL, Product.CNC), leg("1600", "1600", OrderSide.BUY, Product.CNC)));

		assertThat(gtt.placeGtt(intraday)).isInstanceOf(SendResult.Rejected.class);
		assertThat(gtt.placeGtt(twoSides)).isInstanceOf(SendResult.Rejected.class);
		assertThat(gtt.deleteGtt(USER, "not an id")).isInstanceOf(SendResult.Rejected.class);
		api.server.verify(0, anyRequestedFor(anyUrl()));
	}

	// ---------------------------------------------------------------- what became of it

	GttReport found() {
		return gtt.findGtt(USER, "25012900000001").orElseThrow();
	}

	@Test
	void aWaitingGttShowsItsLegsInRisingOrder() {
		api.gtts(listedOco(6));

		GttReport report = found();
		assertThat(report.status()).isEqualTo(Status.ACTIVE);
		assertThat(report.legs()).extracting(l -> l.trigger().intValue()).containsExactly(1400, 1600);
		assertThat(report.legs()).extracting(l -> l.limit().intValue()).containsExactly(1386, 1600);
	}

	@ParameterizedTest
	@CsvSource({ "1", "5", "7" })
	void cancelledRefusedOrExpiredHasEnded(int status) {
		api.gtts(listedOco(status));
		assertThat(found().status()).isEqualTo(Status.ENDED);
	}

	@Test
	void theOrderOfTheLegThatFiredIsFoundInTheOrderBook() {
		api.gtts(listedOco(2));
		api.orders(placed("1", "1:ATABC123XYZ456", "1386", "02-Dec-2026 13:00:00") + "," // an order of our own
				+ placed("2", "1:GTT0001", "1386", "02-Dec-2026 11:00:00") + "," // before this GTT was made
				+ placed("3", "1:GTT0001", "1386", "02-Dec-2026 14:00:00"));

		GttReport report = found();
		assertThat(report.status()).isEqualTo(Status.TRIGGERED);
		assertThat(report.legs()).extracting(GttReport.Leg::orderId).containsExactly("3", null);
		assertThat(report.legs().getFirst().fired()).isTrue();
	}

	@Test
	void firedWithoutAnOrderToShowOrGoneFromTheListIsUnclear() {
		api.gtts(listedOco(2));
		assertThat(found().status()).as("no such order").isEqualTo(Status.UNCLEAR);
		assertThat(found().legs()).hasSize(2);

		api.gtts("");
		assertThat(found().status()).as("not listed").isEqualTo(Status.UNCLEAR);
		assertThat(found().legs()).isEmpty();
	}

	// ---------------------------------------------------------------- finding one again after no answer

	@Test
	void aGttSentWithoutAnAnswerIsFoundByWhatItIs() {
		api.gtts(listedOco(6));
		Instant sent = Instant.ofEpochSecond(MADE - 2);

		assertThat(gtt.findLike(protect(), sent)).get().extracting(GttReport::gttId).isEqualTo("25012900000001");
		assertThat(gtt.findLike(protect(), sent.plusSeconds(3600))).as("made long before").isEmpty();
		assertThat(gtt.findLike(entry(), sent)).as("another shape").isEmpty();
	}
}
