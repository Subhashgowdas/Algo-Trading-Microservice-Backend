package com.algotrade.orderservice.zerodha;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.port.OrderUpdates;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.BrokerOrder;
import com.algotrade.orderservice.trading.BrokerOrderRepository;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Zerodha order updates into the order manager, two ways:
 * <ul>
 *   <li><b>Kite's WebSocket</b>, one per user who has an order live at Zerodha: fills and cancels
 *       arrive within a second. Opened when the first order goes live, closed when none is left,
 *       reopened after a drop with a growing pause (5 s up to 60 s).</li>
 *   <li><b>The order book</b>, read right after every (re)connect, to fill the gap while the socket
 *       was down, and every {@code poll-every} anyway, because a message can be lost.</li>
 * </ul>
 * Both hand the manager the same report, which copes with repeats and with any order. Only one
 * order-service instance may run this (Kite allows three sockets per API key); a leader lock comes
 * with a second instance.
 */
public class ZerodhaOrderUpdates {

	/** Opens a socket; the JDK's in production, a fake in tests. */
	public interface Connector {
		CompletableFuture<WebSocket> connect(URI uri, WebSocket.Listener listener);
	}

	private static final Logger log = LoggerFactory.getLogger(ZerodhaOrderUpdates.class);
	private static final EnumSet<OrderStatus> AT_THE_BROKER = EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.UNKNOWN,
			OrderStatus.OPEN);
	static final Duration FIRST_RETRY = Duration.ofSeconds(5);
	static final Duration LAST_RETRY = Duration.ofSeconds(60);

	/** One user's socket and when the book was last read. */
	private static final class Link {
		volatile WebSocket socket;
		volatile boolean connecting;
		volatile Instant lastPoll = Instant.EPOCH;
		volatile boolean pollNow = true;
		volatile Instant nextAttempt = Instant.EPOCH;
		volatile Duration backoff = FIRST_RETRY;
	}

	private final ZerodhaBroker broker;
	private final BrokerSessions sessions;
	private final BrokerOrderRepository orders;
	private final ObjectProvider<OrderUpdates> listener;
	private final URI streamUrl;
	private final Duration pollEvery;
	private final Clock clock;
	private final Connector connector;
	private final Executor updates;
	private final Map<Long, Link> links = new ConcurrentHashMap<>();

	public ZerodhaOrderUpdates(ZerodhaBroker broker, BrokerSessions sessions, BrokerOrderRepository orders,
			ObjectProvider<OrderUpdates> listener, URI streamUrl, Duration pollEvery, Clock clock,
			Connector connector, Executor updates) {
		this.broker = broker;
		this.sessions = sessions;
		this.orders = orders;
		this.listener = listener;
		this.streamUrl = streamUrl;
		this.pollEvery = pollEvery;
		this.clock = clock;
		this.connector = connector;
		this.updates = updates;
	}

	/** The JDK WebSocket client, 10 s to connect. */
	public static Connector jdkConnector() {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
		return (uri, l) -> http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(uri, l);
	}

	@Scheduled(fixedDelayString = "${app.brokers.zerodha.stream.check-every:5000}")
	public void tick() {
		Map<Long, List<BrokerOrder>> live;
		try {
			// Zerodha's orders are live trading's: read from the live schema only.
			live = ModeContext.call(TradingMode.LIVE,
					() -> orders.findByBrokerCodeAndStatusIn(ZerodhaBroker.CODE, AT_THE_BROKER).stream()
							.collect(Collectors.groupingBy(BrokerOrder::getUserId)));
		} catch (RuntimeException e) {
			log.warn("Kite stream: live orders cannot be read: {}", e.toString());
			return;
		}
		for (Long userId : List.copyOf(links.keySet())) {
			if (!live.containsKey(userId)) {
				close(userId, "no order is live at Zerodha");
			}
		}
		Instant now = clock.instant();
		live.forEach((userId, theirs) -> {
			Link link = links.computeIfAbsent(userId, id -> new Link());
			connectIfDown(userId, link, now);
			boolean connected = link.socket != null && !link.socket.isInputClosed();
			if (link.pollNow || !connected || !now.isBefore(link.lastPoll.plus(pollEvery))) {
				poll(userId, link, theirs, now);
			}
		});
	}

	/** Users with an open socket (for status and tests). */
	public boolean isConnected(long userId) {
		Link link = links.get(userId);
		return link != null && link.socket != null && !link.socket.isInputClosed();
	}

	@PreDestroy
	public void stop() {
		for (Long userId : List.copyOf(links.keySet())) {
			close(userId, "shutting down");
		}
	}

	// ---------------------------------------------------------------- socket

	private void connectIfDown(long userId, Link link, Instant now) {
		if ((link.socket != null && !link.socket.isInputClosed()) || link.connecting || now.isBefore(link.nextAttempt)) {
			return;
		}
		Optional<BrokerSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			log.warn("Kite stream for user {}: session cannot be read: {}", userId, e.getMessage());
			retryLater(link, now);
			return;
		}
		if (session.isEmpty()) {
			retryLater(link, now);
			return;
		}
		link.connecting = true;
		KiteStreamListener socketListener = new KiteStreamListener(userId,
				order -> updates.execute(() -> deliver(userId, order)),
				() -> { },
				why -> onDropped(userId, link, why));
		connector.connect(uri(session.get()), socketListener).whenComplete((socket, error) -> {
			link.connecting = false;
			if (error != null) {
				log.warn("Kite stream for user {}: cannot connect ({}); next try in {} s", userId,
						error.getClass().getSimpleName(), link.backoff.toSeconds());
				retryLater(link, clock.instant());
				return;
			}
			link.socket = socket;
			link.backoff = FIRST_RETRY;
			link.pollNow = true; // whatever happened while it was down
			log.info("Kite stream for user {} connected", userId);
		});
	}

	private void onDropped(long userId, Link link, String why) {
		if (links.get(userId) != link) {
			return; // closed on purpose
		}
		log.warn("Kite stream for user {} {}; reconnecting, the order book covers the gap", userId, why);
		link.socket = null;
		link.pollNow = true;
		retryLater(link, clock.instant());
	}

	private static void retryLater(Link link, Instant now) {
		link.nextAttempt = now.plus(link.backoff);
		Duration doubled = link.backoff.multipliedBy(2);
		link.backoff = doubled.compareTo(LAST_RETRY) > 0 ? LAST_RETRY : doubled;
	}

	private void close(long userId, String why) {
		Link link = links.remove(userId);
		if (link != null && link.socket != null) {
			link.socket.sendClose(WebSocket.NORMAL_CLOSURE, "").exceptionally(e -> null);
			log.info("Kite stream for user {} closed: {}", userId, why);
		}
	}

	/** wss://ws.kite.trade?api_key=…&amp;access_token=… (never logged: it carries the token). */
	private URI uri(BrokerSession session) {
		String query = "api_key=" + URLEncoder.encode(session.apiKey(), StandardCharsets.UTF_8) + "&access_token="
				+ URLEncoder.encode(session.accessToken(), StandardCharsets.UTF_8);
		String base = streamUrl.toString();
		return URI.create(base + (base.contains("?") ? "&" : "?") + query);
	}

	// ---------------------------------------------------------------- updates

	private void deliver(long userId, JsonNode order) {
		BrokerOrderReport report;
		try {
			report = ZerodhaOrders.report(order);
		} catch (RuntimeException e) {
			log.warn("Kite stream for user {}: order message not understood: {}", userId, e.getMessage());
			return;
		}
		// Untagged too: an order a GTT placed carries no tag; the order manager knows it by its id.
		hand(userId, report);
	}

	private void poll(long userId, Link link, List<BrokerOrder> theirs, Instant now) {
		List<BrokerOrderReport> book;
		try {
			book = broker.orders().orderBook(userId);
		} catch (RuntimeException e) {
			log.warn("Kite stream for user {}: order book cannot be read: {}", userId, e.getMessage());
			return;
		}
		link.lastPoll = now;
		link.pollNow = false;
		Map<String, BrokerOrder> byTag = theirs.stream()
				.collect(Collectors.toMap(BrokerOrder::getTag, Function.identity(), (a, b) -> a));
		Map<String, BrokerOrder> byId = theirs.stream().filter(o -> o.getBrokerOrderId() != null)
				.collect(Collectors.toMap(BrokerOrder::getBrokerOrderId, Function.identity(), (a, b) -> a));
		for (BrokerOrderReport report : book) {
			BrokerOrder ours = report.tag() != null ? byTag.get(report.tag())
					: report.brokerOrderId() == null ? null : byId.get(report.brokerOrderId());
			// Orders still being sent or looked up are the reconciler's; here: news about open ones.
			if (ours != null && ours.getStatus() == OrderStatus.OPEN && report.status() != OrderStatus.OPEN) {
				hand(userId, report);
			}
		}
	}

	private void hand(long userId, BrokerOrderReport report) {
		try {
			listener.getObject().onUpdate(ZerodhaBroker.CODE, userId, report);
		} catch (RuntimeException e) {
			log.error("Kite update for order {} could not be applied; the next poll tries again", report.tag(), e);
		}
	}
}
