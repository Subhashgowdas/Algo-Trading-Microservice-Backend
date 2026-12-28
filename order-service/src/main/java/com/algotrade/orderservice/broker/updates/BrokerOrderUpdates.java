package com.algotrade.orderservice.broker.updates;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;

import com.algotrade.orderservice.broker.BrokerProfile;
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
 * One live broker's order updates into the order manager, two ways:
 * <ul>
 *   <li><b>The broker's WebSocket</b> ({@link OrderSocket}), one per user who has an order live there:
 *       fills and cancels arrive within a second. Opened when the first order goes live, closed when
 *       none is left, reopened after a drop or a silence with a growing pause (5 s up to 60 s).</li>
 *   <li><b>The order book</b>, read right after every (re)connect, to fill the gap while the socket
 *       was down, and every {@code poll-every} anyway, because a message can be lost.</li>
 * </ul>
 * Both hand the manager the same report, which copes with repeats and with any order. Only one
 * order-service instance may run this (brokers allow few sockets per app); a leader lock comes with a
 * second instance.
 */
public final class BrokerOrderUpdates {

	/** Opens a socket; the JDK's in production, a fake in tests. */
	public interface Connector {
		CompletableFuture<WebSocket> connect(OrderSocket.Address address, WebSocket.Listener listener);
	}

	/** Every order in the user's order book of the day, in our terms. */
	public interface OrderBook {
		List<BrokerOrderReport> read(long userId);
	}

	/** Where live orders are kept, who is told of news, and what runs it. */
	public record Wiring(BrokerOrderRepository orders, ObjectProvider<OrderUpdates> listener, Clock clock,
			Connector connector, Executor updates) {

		/** The JDK's sockets, and updates applied one at a time, in arrival order, off their threads. */
		public static Wiring of(String brokerCode, BrokerOrderRepository orders, ObjectProvider<OrderUpdates> listener,
				Clock clock) {
			return new Wiring(orders, listener, clock, jdkConnector(), Executors.newSingleThreadExecutor(
					Thread.ofPlatform().name(brokerCode.toLowerCase(java.util.Locale.ROOT) + "-updates").daemon().factory()));
		}
	}

	private static final Logger log = LoggerFactory.getLogger(BrokerOrderUpdates.class);
	private static final EnumSet<OrderStatus> AT_THE_BROKER = EnumSet.of(OrderStatus.PENDING_SEND, OrderStatus.UNKNOWN,
			OrderStatus.OPEN);
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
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
		volatile Instant lastHeard = Instant.EPOCH;
		volatile Instant lastPing = Instant.EPOCH;

		boolean connected() {
			WebSocket open = socket;
			return open != null && !open.isInputClosed();
		}
	}

	private final String brokerCode;
	private final String broker;
	private final OrderBook book;
	private final OrderSocket protocol;
	private final BrokerSessions sessions;
	private final Duration pollEvery;
	private final BrokerOrderRepository orders;
	private final ObjectProvider<OrderUpdates> listener;
	private final Clock clock;
	private final Connector connector;
	private final Executor updates;
	private final Map<Long, Link> links = new ConcurrentHashMap<>();

	public BrokerOrderUpdates(String brokerCode, OrderBook book, OrderSocket protocol, BrokerSessions sessions,
			Duration pollEvery, Wiring wiring) {
		this.brokerCode = brokerCode;
		this.broker = BrokerProfile.name(brokerCode);
		this.book = book;
		this.protocol = protocol;
		this.sessions = sessions;
		this.pollEvery = pollEvery;
		this.orders = wiring.orders();
		this.listener = wiring.listener();
		this.clock = wiring.clock();
		this.connector = wiring.connector();
		this.updates = wiring.updates();
	}

	/** The JDK WebSocket client. */
	private static Connector jdkConnector() {
		HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
		return (address, l) -> {
			WebSocket.Builder builder = http.newWebSocketBuilder().connectTimeout(CONNECT_TIMEOUT);
			address.headers().forEach(builder::header);
			return builder.buildAsync(address.uri(), l);
		};
	}

	@Scheduled(fixedDelayString = "${app.trading.order-updates.check-every:5000}")
	public void tick() {
		Map<Long, List<BrokerOrder>> live;
		try {
			// A live broker's orders are live trading's: read from the live schema only.
			live = ModeContext.call(TradingMode.LIVE,
					() -> orders.findByBrokerCodeAndStatusIn(brokerCode, AT_THE_BROKER).stream()
							.collect(Collectors.groupingBy(BrokerOrder::getUserId)));
		} catch (RuntimeException e) {
			log.warn("{} order stream: live orders cannot be read: {}", broker, e.toString());
			return;
		}
		for (Long userId : List.copyOf(links.keySet())) {
			if (!live.containsKey(userId)) {
				close(userId, "no order is live there");
			}
		}
		Instant now = clock.instant();
		live.forEach((userId, theirs) -> {
			Link link = links.computeIfAbsent(userId, id -> new Link());
			dropIfSilent(userId, link, now);
			connectIfDown(userId, link, now);
			pingIfDue(link, now);
			if (link.pollNow || !link.connected() || !now.isBefore(link.lastPoll.plus(pollEvery))) {
				poll(userId, link, theirs, now);
			}
		});
	}

	/** Whether the user has an open socket (for status and tests). */
	public boolean isConnected(long userId) {
		Link link = links.get(userId);
		return link != null && link.connected();
	}

	@PreDestroy
	public void stop() {
		for (Long userId : List.copyOf(links.keySet())) {
			close(userId, "shutting down");
		}
		if (updates instanceof ExecutorService own) {
			own.shutdown();
		}
	}

	// ---------------------------------------------------------------- socket

	private void connectIfDown(long userId, Link link, Instant now) {
		if (link.connected() || link.connecting || now.isBefore(link.nextAttempt)) {
			return;
		}
		Optional<BrokerSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			log.warn("{} order stream for user {}: session cannot be read: {}", broker, userId, e.getMessage());
			retryLater(link, now);
			return;
		}
		if (session.isEmpty()) {
			retryLater(link, now);
			return;
		}
		link.connecting = true;
		OrderSocketListener socketListener = new OrderSocketListener(
				message -> updates.execute(() -> deliver(userId, message)),
				() -> link.lastHeard = clock.instant(),
				why -> onDropped(userId, link, why));
		connector.connect(protocol.address(session.get()), socketListener).whenComplete((socket, error) -> {
			link.connecting = false;
			if (error != null) {
				log.warn("{} order stream for user {}: cannot connect ({}); next try in {} s", broker, userId,
						error.getClass().getSimpleName(), link.backoff.toSeconds());
				retryLater(link, clock.instant());
				return;
			}
			if (links.get(userId) != link) {
				socket.abort(); // no longer wanted: closed while it was connecting
				return;
			}
			if (protocol.hello() != null) {
				socket.sendText(protocol.hello(), true);
			}
			link.lastHeard = clock.instant();
			link.lastPing = link.lastHeard;
			link.socket = socket;
			link.backoff = FIRST_RETRY;
			link.pollNow = true; // whatever happened while it was down
			log.info("{} order stream for user {} connected", broker, userId);
		});
	}

	private void pingIfDue(Link link, Instant now) {
		WebSocket socket = link.socket;
		if (protocol.ping() == null || socket == null || socket.isOutputClosed()
				|| now.isBefore(link.lastPing.plus(protocol.pingEvery()))) {
			return;
		}
		link.lastPing = now;
		socket.sendText(protocol.ping(), true);
	}

	/** A line that went quiet without closing (a network change, a stalled proxy) is dropped here. */
	private void dropIfSilent(long userId, Link link, Instant now) {
		WebSocket socket = link.socket;
		if (socket != null && now.isAfter(link.lastHeard.plus(protocol.silentFor()))) {
			onDropped(userId, link, "said nothing for " + protocol.silentFor().toSeconds() + " s");
			socket.abort();
		}
	}

	private void onDropped(long userId, Link link, String why) {
		if (links.get(userId) != link || link.socket == null) {
			return; // closed on purpose, or already known
		}
		log.warn("{} order stream for user {} {}; reconnecting, the order book covers the gap", broker, userId, why);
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
			log.info("{} order stream for user {} closed: {}", broker, userId, why);
		}
	}

	// ---------------------------------------------------------------- updates

	private void deliver(long userId, String message) {
		List<BrokerOrderReport> reports;
		try {
			reports = protocol.read(message);
		} catch (RuntimeException e) {
			log.warn("{} order stream for user {}: message not understood: {}", broker, userId, e.toString());
			return;
		}
		// Untagged too: an order a GTT placed carries no tag of ours; the order manager knows it by its id.
		reports.forEach(report -> hand(userId, report));
	}

	private void poll(long userId, Link link, List<BrokerOrder> theirs, Instant now) {
		List<BrokerOrderReport> reports;
		try {
			reports = book.read(userId);
		} catch (RuntimeException e) {
			log.warn("{} order stream for user {}: order book cannot be read: {}", broker, userId, e.getMessage());
			return;
		}
		link.lastPoll = now;
		link.pollNow = false;
		Map<String, BrokerOrder> byTag = theirs.stream()
				.collect(Collectors.toMap(BrokerOrder::getTag, Function.identity(), (a, b) -> a));
		Map<String, BrokerOrder> byId = theirs.stream().filter(o -> o.getBrokerOrderId() != null)
				.collect(Collectors.toMap(BrokerOrder::getBrokerOrderId, Function.identity(), (a, b) -> a));
		for (BrokerOrderReport report : reports) {
			BrokerOrder ours = report.tag() != null ? byTag.get(report.tag())
					: report.brokerOrderId() == null ? null : byId.get(report.brokerOrderId());
			// Orders still being sent or looked up are the reconciler's; here: news about open ones.
			if (ours != null && ours.getStatus() == OrderStatus.OPEN && (report.status() != OrderStatus.OPEN
					|| report.triggered() && ours.getTriggeredAt() == null)) {
				hand(userId, report);
			}
		}
	}

	private void hand(long userId, BrokerOrderReport report) {
		try {
			listener.getObject().onUpdate(brokerCode, userId, report);
		} catch (RuntimeException e) {
			log.error("{} update for order {} could not be applied; the next poll tries again", broker, report.tag(), e);
		}
	}
}
