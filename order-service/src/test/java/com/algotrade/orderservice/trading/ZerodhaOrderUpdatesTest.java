package com.algotrade.orderservice.trading;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.WebSocket;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.broker.updates.BrokerOrderUpdates;
import com.algotrade.orderservice.broker.updates.OrderSocket;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.zerodha.ZerodhaBroker;
import com.algotrade.orderservice.zerodha.ZerodhaProperties;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Zerodha's order updates reaching the order manager: over the socket, and from the order book
 * when the socket is down or quiet. Kite's order book is simulated; the socket is a fake that
 * hands the test the listener Kite's messages would go to.
 */
class ZerodhaOrderUpdatesTest {

	static final long USER = TradingHarness.USER;
	static final Duration POLL_EVERY = Duration.ofSeconds(30);
	static WireMockServer kite;

	Optional<BrokerSession> session = Optional.of(new BrokerSession("kite_api_key", "kite_access_token"));
	BrokerSessions sessions = userId -> session;
	TradingHarness h;
	ZerodhaBroker zerodha;
	BrokerOrderUpdates stream;

	/** Every connect: where to, and the listener Kite's messages go to. */
	List<URI> connects = new ArrayList<>();
	List<WebSocket.Listener> listeners = new ArrayList<>();
	List<WebSocket> sockets = new ArrayList<>();
	boolean refuseConnects;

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
		kite.stubFor(post("/orders/regular").willReturn(okJson("{\"status\":\"success\",\"data\":{\"order_id\":\"1001\"}}")));
		book("");
		zerodha = new ZerodhaBroker(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "CNC", "-1",
				Duration.ofSeconds(1), Duration.ofMillis(800)), sessions, TestBrokers.NO_PRICES, Clock.systemUTC());
		h = new TradingHarness(zerodha.broker());
		@SuppressWarnings("unchecked")
		ObjectProvider<OrderUpdates> listener = mock(ObjectProvider.class);
		when(listener.getObject()).thenReturn(h.manager);
		stream = zerodha.updates(URI.create("wss://ws.kite.test"), POLL_EVERY, sessions,
				new BrokerOrderUpdates.Wiring(orderRepository(), listener, h.clock, this::connect, Runnable::run));
	}

	@AfterEach
	void journalRebuildsTheTables() {
		for (TradePlan plan : h.plans) {
			assertThat(h.journalDifferences(plan.getId())).as("journal replay of plan " + plan.getId()).isEmpty();
		}
	}

	private BrokerOrderRepository orderRepository() {
		// The harness's in-memory table, through the same query the stream uses.
		return h.orderRepository();
	}

	private CompletableFuture<WebSocket> connect(OrderSocket.Address address, WebSocket.Listener listener) {
		connects.add(address.uri());
		listeners.add(listener);
		if (refuseConnects) {
			return CompletableFuture.failedFuture(new java.io.IOException("refused"));
		}
		WebSocket socket = mock(WebSocket.class);
		when(socket.sendClose(anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(socket));
		sockets.add(socket);
		listener.onOpen(socket);
		return CompletableFuture.completedFuture(socket);
	}

	private static void book(String orders) {
		kite.stubFor(get("/orders").willReturn(okJson("{\"status\":\"success\",\"data\":[" + orders + "]}")));
	}

	private static String kiteOrder(String id, String tag, String status, String average) {
		return "{\"order_id\":\"" + id + "\",\"tag\":\"" + tag + "\",\"status\":\"" + status + "\",\"average_price\":"
				+ average + ",\"quantity\":10,\"filled_quantity\":" + ("COMPLETE".equals(status) ? 10 : 0) + "}";
	}

	private long limitLong() {
		return h.submit(ZerodhaBroker.CODE, Side.LONG, EntryType.LIMIT, "1495", "1490", "1530", 10, null);
	}

	private int bookReads() {
		return kite.findAll(getRequestedFor(urlEqualTo("/orders"))).size();
	}

	@Test
	void aLiveOrderOpensTheSocketWithTheUsersSession() {
		limitLong();

		stream.tick();
		stream.tick();

		assertThat(connects).hasSize(1);
		assertThat(connects.getFirst().toString())
				.isEqualTo("wss://ws.kite.test?api_key=kite_api_key&access_token=kite_access_token");
		assertThat(stream.isConnected(USER)).isTrue();
		assertThat(bookReads()).as("the book is read once after connecting, to cover the gap").isEqualTo(1);
	}

	@Test
	void aFillOnTheSocketReachesTheOrderManager() {
		long id = limitLong();
		stream.tick();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);

		listeners.getFirst().onText(sockets.getFirst(), "{\"type\":\"order\",\"data\":"
				+ kiteOrder("1001", entry.getTag(), "COMPLETE", "1494.5") + "}", true);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.FILLED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.OPEN);
	}

	@Test
	void aSocketThatFallsSilentIsReplacedAndTheBookCoversTheGap() {
		limitLong();
		stream.tick();
		h.clock.advance(Duration.ofSeconds(50));
		listeners.getFirst().onText(sockets.getFirst(), "{\"type\":\"message\"}", true); // still there
		h.clock.advance(Duration.ofSeconds(50));
		stream.tick();
		assertThat(connects).hasSize(1);
		int reads = bookReads();

		h.clock.advance(Duration.ofSeconds(61));
		stream.tick();
		assertThat(bookReads()).isGreaterThan(reads);
		h.clock.advance(Duration.ofSeconds(5));
		stream.tick();

		assertThat(connects).hasSize(2);
		assertThat(stream.isConnected(USER)).isTrue();
	}

	@Test
	void aFillTheSocketMissedIsFoundInTheBook() {
		long id = limitLong();
		stream.tick();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		book(kiteOrder("1001", entry.getTag(), "COMPLETE", "1494.5"));

		h.clock.advance(Duration.ofSeconds(10));
		stream.tick();
		assertThat(entry.getStatus()).as("not due yet").isEqualTo(OrderStatus.OPEN);

		h.clock.advance(POLL_EVERY);
		stream.tick();
		assertThat(entry.getStatus()).isEqualTo(OrderStatus.FILLED);
	}

	@Test
	void aDroppedSocketIsReopenedWithAPauseAndTheBookCoversTheGap() {
		long id = limitLong();
		stream.tick();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);

		listeners.getFirst().onClose(sockets.getFirst(), 1006, "");
		book(kiteOrder("1001", entry.getTag(), "CANCELLED", "0"));
		stream.tick();

		assertThat(connects).as("waits before reconnecting").hasSize(1);
		assertThat(entry.getStatus()).as("read from the book while down").isEqualTo(OrderStatus.CANCELLED);
	}

	@Test
	void aSocketThatWillNotOpenIsRetriedLessAndLessOften() {
		refuseConnects = true;
		limitLong();

		stream.tick();
		h.clock.advance(Duration.ofSeconds(4));
		stream.tick();
		assertThat(connects).hasSize(1);
		h.clock.advance(Duration.ofSeconds(2));
		stream.tick();
		assertThat(connects).hasSize(2);
		h.clock.advance(Duration.ofSeconds(6));
		stream.tick();
		assertThat(connects).as("now waits 10 s").hasSize(2);
		h.clock.advance(Duration.ofSeconds(5));
		stream.tick();
		assertThat(connects).hasSize(3);
	}

	@Test
	void theSocketClosesWhenNoOrderIsLive() {
		long id = limitLong();
		stream.tick();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		listeners.getFirst().onText(sockets.getFirst(), "{\"type\":\"order\",\"data\":"
				+ kiteOrder("1001", entry.getTag(), "CANCELLED", "0") + "}", true);

		stream.tick();

		verify(sockets.getFirst()).sendClose(WebSocket.NORMAL_CLOSURE, "");
		assertThat(stream.isConnected(USER)).isFalse();
	}

	@Test
	void withoutALoginThereIsNoSocket() {
		limitLong();
		session = Optional.empty();

		stream.tick();

		assertThat(connects).isEmpty();
	}

	@Test
	void ordersPlacedOnKiteDirectlyAreLeftAlone() {
		long id = limitLong();
		stream.tick();

		listeners.getFirst().onText(sockets.getFirst(), "{\"type\":\"order\",\"data\":{\"order_id\":\"5\",\"status\":"
				+ "\"COMPLETE\",\"tag\":null,\"average_price\":10,\"filled_quantity\":1,\"quantity\":1}}", true);

		assertThat(h.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.OPEN);
	}
}
