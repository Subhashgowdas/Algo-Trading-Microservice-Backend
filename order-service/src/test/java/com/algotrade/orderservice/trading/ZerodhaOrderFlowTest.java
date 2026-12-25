package com.algotrade.orderservice.trading;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.zerodha.ZerodhaBroker;
import com.algotrade.orderservice.zerodha.ZerodhaProperties;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.security.brokersession.BrokerSession;
import com.github.tomakehurst.wiremock.WireMockServer;

/**
 * The order manager driving the real Zerodha adapter against a simulated Kite: a plan's entry,
 * its stop and target, a timeout, a refusal and a partial fill, end to end.
 * <p>
 * Kite does not push yet (its order stream comes next), so a fill is delivered the way that stream
 * will deliver it: the adapter's own report of the order, handed to {@link OrderManager#onUpdate}.
 */
class ZerodhaOrderFlowTest {

	static final long USER = TradingHarness.USER;
	static WireMockServer kite;

	Optional<BrokerSession> session = Optional.of(new BrokerSession("kite_api_key", "kite_access_token"));
	ZerodhaBroker zerodha;
	TradingHarness h;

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
		zerodha = new ZerodhaBroker(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "CNC", "-1",
				Duration.ofSeconds(1), Duration.ofSeconds(2)), userId -> session, TestBrokers.NO_PRICES,
				Clock.systemUTC());
		h = new TradingHarness(zerodha.broker());
	}

	@AfterEach
	void journalRebuildsTheTables() {
		for (TradePlan plan : h.plans) {
			assertThat(h.journalDifferences(plan.getId())).as("journal replay of plan " + plan.getId()).isEmpty();
		}
	}

	private long marketLong() {
		return h.submit(ZerodhaBroker.CODE, Side.LONG, EntryType.MARKET, "1500", "1490", "1530", 10, null);
	}

	private static void acceptsAs(String orderType, String orderId) {
		kite.stubFor(post("/orders/regular").withRequestBody(containing("order_type=" + orderType))
				.willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"" + orderId + "\"}}")));
	}

	private static void book(String json) {
		kite.stubFor(get("/orders").willReturn(okJson("{\"status\":\"success\",\"data\":[" + json + "]}")));
	}

	private static String kiteOrder(String id, String tag, String status, String average, int filled) {
		return "{\"order_id\":\"" + id + "\",\"tag\":\"" + tag + "\",\"status\":\"" + status
				+ "\",\"average_price\":" + average + ",\"quantity\":10,\"filled_quantity\":" + filled + "}";
	}

	/** What Kite's order stream will do: report the order's new state to the manager. */
	private void kiteReports(String tag) {
		h.manager.onUpdate(ZerodhaBroker.CODE, USER, zerodha.broker().orders().findByTag(USER, tag).orElseThrow());
	}

	@Test
	void aFilledEntryGetsItsStopAndTargetAtZerodha() {
		acceptsAs("MARKET", "1001");
		acceptsAs("SL-M", "1002");
		acceptsAs("LIMIT", "1003");

		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		assertThat(entry.getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(entry.getBrokerOrderId()).isEqualTo("1001");

		book(kiteOrder("1001", entry.getTag(), "COMPLETE", "1500.5", 10));
		kiteReports(entry.getTag());

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.FILLED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo(new BigDecimal("1500.5"));
		BrokerOrder stop = h.order(id, OrderRole.STOP);
		BrokerOrder target = h.order(id, OrderRole.TARGET);
		assertThat(stop.getBrokerOrderId()).isEqualTo("1002");
		assertThat(target.getBrokerOrderId()).isEqualTo("1003");
		kite.verify(postRequestedFor(urlEqualTo("/orders/regular"))
				.withFormParam("tag", equalTo(stop.getTag()))
				.withFormParam("transaction_type", equalTo("SELL"))
				.withFormParam("order_type", equalTo("SL-M"))
				.withFormParam("trigger_price", equalTo("1490"))
				.withFormParam("quantity", equalTo("10")));
		kite.verify(postRequestedFor(urlEqualTo("/orders/regular"))
				.withFormParam("tag", equalTo(target.getTag()))
				.withFormParam("order_type", equalTo("LIMIT"))
				.withFormParam("price", equalTo("1530")));
	}

	@Test
	void aTimedOutEntryIsFoundAtZerodhaByItsTagAndNeverSentAgain() {
		kite.stubFor(post("/orders/regular").willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"2001\"}}")
				.withFixedDelay(2_700)));

		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		assertThat(entry.getStatus()).isEqualTo(OrderStatus.UNKNOWN);

		book(kiteOrder("2001", entry.getTag(), "OPEN", "0", 0));
		h.manager.lookup(entry.getId(), false);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(entry.getBrokerOrderId()).isEqualTo("2001");
		kite.verify(1, postRequestedFor(urlEqualTo("/orders/regular")));
	}

	@Test
	void aTimedOutEntryZerodhaNeverGotFailsThePlanAfterTheLastLookup() {
		kite.stubFor(post("/orders/regular").willReturn(aResponse().withFixedDelay(2_700)));
		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		book(kiteOrder("9", "ATSOMEONEELSE1", "COMPLETE", "10", 10));

		for (int i = 0; i < OrderManager.LOOKUPS.size(); i++) {
			h.manager.lookup(entry.getId(), false);
		}

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.REJECTED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		kite.verify(1, postRequestedFor(urlEqualTo("/orders/regular")));
	}

	@Test
	void zerodhasRefusalFailsThePlanWithZerodhasReason() {
		kite.stubFor(post("/orders/regular").willReturn(aResponse().withStatus(400).withBody(
				"{\"status\":\"error\",\"error_type\":\"MarginException\",\"message\":\"Insufficient funds. Required margin is 15005.00\"}")));

		long id = marketLong();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).contains("Insufficient funds");
		assertThat(h.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.REJECTED);
	}

	@Test
	void anExpiredLoginFailsThePlanAndSendsNothing() {
		session = Optional.empty();

		long id = marketLong();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).contains("log in");
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void aPartialFillIsAnAlertForAPerson() {
		kite.stubFor(post("/orders/regular").willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"3001\"}}")));
		long id = h.submit(ZerodhaBroker.CODE, Side.LONG, EntryType.LIMIT, "1495", "1490", "1530", 10, null);
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);

		book(kiteOrder("3001", entry.getTag(), "CANCELLED", "1495", 3));
		kiteReports(entry.getTag());

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(h.eventTypes(id)).contains("PARTIAL_FILL");
	}
}
