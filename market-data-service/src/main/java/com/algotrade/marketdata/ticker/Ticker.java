package com.algotrade.marketdata.ticker;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.port.TickStream;
import com.algotrade.marketdata.port.TickerChannel;
import com.algotrade.marketdata.port.TickerChannel.Frame;
import com.algotrade.marketdata.port.TickerChannel.Message;
import com.algotrade.marketdata.port.TickerProtocol;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * A broker's live price sockets, one per user who wants something streamed, opened with that user's own
 * login. Every second ({@link #tick}) it brings each socket in line with {@link Subscriptions#desired()}: it opens
 * a socket when a user starts watching, subscribes and unsubscribes the difference, sets each
 * instrument's mode, and closes the socket when nothing is wanted. A socket that drops, or that sent
 * nothing for its {@code silentFor}, is reopened with a growing pause (2 s up to 60 s) and everything is
 * subscribed again. When a broker's socket does not take everything, the instruments most relied on are streamed
 * and the others are {@link #left}. Ticks go into the {@link TickBook} and to the listeners (live candles).
 * What is sent and what comes back is the broker's {@link TickerProtocol}.
 */
public class Ticker implements TickStream {

	/** Opens a socket; the JDK's in production, a fake in tests. */
	public interface Connector {
		CompletableFuture<WebSocket> connect(URI uri, Map<String, String> headers, WebSocket.Listener listener);
	}

	private static final Logger log = LoggerFactory.getLogger(Ticker.class);
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
	/** A broker that takes longer than this to accept the login does not. */
	private static final Duration LOGIN_TIMEOUT = Duration.ofSeconds(15);
	static final Duration FIRST_RETRY = Duration.ofSeconds(2);
	static final Duration LAST_RETRY = Duration.ofSeconds(60);

	private static final class Link {
		volatile WebSocket socket;
		volatile TickerChannel channel;
		volatile boolean connecting;
		volatile Instant connectedAt = Instant.EPOCH;
		volatile Instant lastMessage = Instant.EPOCH;
		volatile Instant nextAttempt = Instant.EPOCH;
		volatile Duration backoff = FIRST_RETRY;
		volatile boolean everHeard;
		/** Wanted, but more than the socket takes. */
		volatile Map<Long, Mode> left = Map.of();
		final Map<Long, Mode> sent = new ConcurrentHashMap<>();
		CompletableFuture<?> sending = CompletableFuture.completedFuture(null);

		boolean open() {
			WebSocket now = socket;
			return now != null && !now.isInputClosed();
		}
	}

	private final BrokerAccess access;
	private final TickerProtocol protocol;
	private final Subscriptions subscriptions;
	private final TickBook book;
	private final List<Consumer<Tick>> listeners;
	private final Clock clock;
	private final Connector connector;
	private final Map<Long, Link> links = new ConcurrentHashMap<>();

	public Ticker(BrokerAccess access, TickerProtocol protocol, Subscriptions subscriptions, TickBook book,
			List<Consumer<Tick>> listeners, Clock clock, Connector connector) {
		this.access = access;
		this.protocol = protocol;
		this.subscriptions = subscriptions;
		this.book = book;
		this.listeners = List.copyOf(listeners);
		this.clock = clock;
		this.connector = connector;
	}

	/** The JDK WebSocket client. */
	public static Connector jdkConnector() {
		HttpClient http = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
		return (uri, headers, listener) -> {
			WebSocket.Builder socket = http.newWebSocketBuilder().connectTimeout(CONNECT_TIMEOUT);
			headers.forEach(socket::header);
			return socket.buildAsync(uri, listener);
		};
	}

	/** Brings every socket in line with what is wanted now; run every second. */
	public void tick() {
		if (!access.enabled()) {
			return;
		}
		Map<Long, Map<Long, Mode>> desired = subscriptions.desired();
		for (Long userId : List.copyOf(links.keySet())) {
			if (desired.getOrDefault(userId, Map.of()).isEmpty()) {
				close(userId, "nothing is watched");
			}
		}
		Instant now = clock.instant();
		desired.forEach((userId, tokens) -> {
			Link link = links.computeIfAbsent(userId, id -> new Link());
			if (!link.open()) {
				connectIfDown(userId, link, now);
			} else if (now.isAfter(link.lastMessage.plus(link.channel.silentFor()))) {
				log.warn("{} sent nothing for {} s; reopening", of(userId), link.channel.silentFor().toSeconds());
				reopen(userId, link, "went silent");
			} else if (!link.channel.ready() && now.isAfter(link.connectedAt.plus(LOGIN_TIMEOUT))) {
				reopen(userId, link, "did not answer the login");
			} else {
				send(link, link.channel.heartbeat(now));
				sync(userId, link, tokens);
			}
		});
	}

	/**
	 * Whether {@code token}'s tick in the book is from a socket that is open and subscribed to it now with at least
	 * {@code mode}, so a read can use it without asking the broker again.
	 */
	public boolean isLive(long token, Mode mode) {
		return streaming(token, mode).findAny().isPresent();
	}

	/**
	 * When the price of {@code token} in the book was last known to be the current one: now while its socket is heard, for
	 * a new price would have come; else when the socket was last heard. Empty when none streams it.
	 */
	public Optional<Instant> currentAt(long token) {
		Instant now = clock.instant();
		return streaming(token, Mode.LTP)
				.map(link -> now.isAfter(link.lastMessage.plus(link.channel.silentFor().dividedBy(2))) ? link.lastMessage : now)
				.max(Comparator.naturalOrder());
	}

	/** The open sockets that gave the tick of {@code token} in the book, subscribed to it with at least {@code mode}. */
	private Stream<Link> streaming(long token, Mode mode) {
		Instant received = book.get(token).map(TickBook.Entry::tick).filter(tick -> Tick.STREAM.equals(tick.source()))
				.map(Tick::receivedAt).orElse(null);
		return received == null ? Stream.empty() : links.values().stream().filter(link -> {
			Mode streamed = link.sent.get(token);
			return link.open() && streamed != null && streamed.ordinal() >= mode.ordinal() && !received.isBefore(link.connectedAt);
		});
	}

	@Override
	public boolean isConnected(long userId) {
		Link link = links.get(userId);
		return link != null && link.open() && link.channel.ready();
	}

	@Override
	public int subscribed(long userId) {
		Link link = links.get(userId);
		return link == null ? 0 : link.sent.size();
	}

	/** Each user's instruments that are wanted and not streamed: more than the broker's socket takes. */
	public Map<Long, Map<Long, Mode>> left() {
		Map<Long, Map<Long, Mode>> left = new LinkedHashMap<>();
		links.forEach((userId, link) -> {
			if (link.open() && !link.left.isEmpty()) {
				left.put(userId, link.left);
			}
		});
		return left;
	}

	public void stop() {
		for (Long userId : List.copyOf(links.keySet())) {
			close(userId, "shutting down");
		}
	}

	// ---------------------------------------------------------------- socket

	private void connectIfDown(long userId, Link link, Instant now) {
		if (link.connecting || now.isBefore(link.nextAttempt)) {
			return;
		}
		Optional<BrokerSession> session;
		TickerChannel channel;
		try {
			session = access.find(userId);
			channel = session.map(protocol::open).orElse(null);
		} catch (RuntimeException e) {
			log.warn("{} cannot be opened: {}", of(userId), e.getMessage());
			retryLater(link, now);
			return;
		}
		if (channel == null) {
			retryLater(link, now);
			return;
		}
		link.connecting = true;
		link.channel = channel;
		link.everHeard = false;
		TickerListener listener = new TickerListener(of(userId), channel, message -> hear(userId, link, channel, message),
				() -> link.lastMessage = clock.instant(), why -> dropped(userId, link, why), clock);
		connector.connect(channel.uri(), channel.headers(), listener).whenComplete((socket, error) -> {
			link.connecting = false;
			if (error != null) {
				log.warn("{} cannot connect ({}); next try in {} s", of(userId), cause(error), link.backoff.toSeconds());
				if (isRefused(error)) {
					access.forget(userId); // perhaps a new login since: ask broker-service again
				}
				retryLater(link, clock.instant());
				return;
			}
			if (links.get(userId) != link) {
				socket.abort(); // nothing is watched any more
				return;
			}
			synchronized (link) {
				link.sent.clear();
				link.sending = CompletableFuture.completedFuture(null);
				link.connectedAt = clock.instant();
				link.lastMessage = link.connectedAt;
				link.socket = socket;
			}
			log.info("{} connected", of(userId));
			send(link, channel.opening());
			sync(userId, link, subscriptions.desired().getOrDefault(userId, Map.of()));
		});
	}

	private void hear(long userId, Link link, TickerChannel channel, Message message) {
		if (message.notice() != null) {
			log.warn("{} says: {}", of(userId), message.notice());
		}
		if (message.refused()) {
			access.forget(userId);
			reopen(userId, link, "was refused");
			return;
		}
		send(link, message.replies());
		if (!link.everHeard && channel.ready()) {
			link.everHeard = true;
			link.backoff = FIRST_RETRY; // it works: the next drop is tried again at once
			sync(userId, link, subscriptions.desired().getOrDefault(userId, Map.of()));
		}
		message.ticks().forEach(this::keep);
	}

	private void keep(Tick tick) {
		book.put(tick);
		for (Consumer<Tick> listener : listeners) {
			try {
				listener.accept(tick);
			} catch (RuntimeException e) {
				log.warn("A tick listener failed", e);
			}
		}
	}

	/** Sends the difference between what is subscribed and what is wanted. */
	private void sync(long userId, Link link, Map<Long, Mode> wanted) {
		synchronized (link) {
			if (!link.open() || link.socket.isOutputClosed() || !link.channel.ready()) {
				return;
			}
			Map<Long, Mode> streamed = fitting(link, userId, wanted);
			if (streamed.equals(link.sent)) {
				return;
			}
			send(link, link.channel.change(Map.copyOf(link.sent), streamed));
			link.sent.keySet().retainAll(streamed.keySet());
			link.sent.putAll(streamed);
			log.debug("{}: {} instruments now", of(userId), link.sent.size());
		}
	}

	/**
	 * What of {@code wanted} the socket takes, the most needed first: as many instruments as it can with their price,
	 * then their depth where there is room left.
	 */
	private Map<Long, Mode> fitting(Link link, long userId, Map<Long, Mode> wanted) {
		TickerChannel channel = link.channel;
		int room = channel.capacity();
		if (wanted.values().stream().mapToInt(channel::cost).sum() <= room) {
			link.left = Map.of();
			return wanted;
		}
		Map<Long, Mode> taken = new LinkedHashMap<>();
		Map<Long, Mode> left = new LinkedHashMap<>();
		for (Map.Entry<Long, Mode> e : wanted.entrySet()) {
			Mode least = e.getValue().ordinal() > Mode.QUOTE.ordinal() ? Mode.QUOTE : e.getValue();
			if (channel.cost(least) <= room) {
				taken.put(e.getKey(), least);
				room -= channel.cost(least);
			} else {
				left.put(e.getKey(), e.getValue());
			}
		}
		for (Map.Entry<Long, Mode> e : taken.entrySet()) {
			Mode full = wanted.get(e.getKey());
			int more = channel.cost(full) - channel.cost(e.getValue());
			if (more <= room) {
				e.setValue(full);
				room -= more;
			}
		}
		if (link.left.isEmpty() && !left.isEmpty()) {
			log.warn("{}: {} instruments are wanted and the broker streams {}; the others are read every few seconds",
					of(userId), wanted.size(), taken.size());
		}
		link.left = left;
		return taken;
	}

	private static void send(Link link, List<Frame> frames) {
		synchronized (link) {
			WebSocket socket = link.socket;
			if (socket == null) {
				return;
			}
			for (Frame frame : frames) {
				link.sending = link.sending.thenCompose(x -> switch (frame) {
					case Frame.Text t -> socket.sendText(t.text(), true);
					case Frame.Binary b -> socket.sendBinary(ByteBuffer.wrap(b.bytes()), true);
					case Frame.Ping p -> socket.sendPing(ByteBuffer.allocate(0));
				}).exceptionally(e -> null);
			}
		}
	}

	private void reopen(long userId, Link link, String why) {
		WebSocket socket = link.socket;
		dropped(userId, link, why);
		if (socket != null) {
			socket.abort();
		}
	}

	private void dropped(long userId, Link link, String why) {
		if (links.get(userId) != link) {
			return; // closed on purpose
		}
		synchronized (link) {
			if (link.socket == null) {
				return;
			}
			link.socket = null;
			link.sent.clear();
			link.left = Map.of();
		}
		log.warn("{} {}; reconnecting", of(userId), why);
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
			WebSocket socket = link.socket;
			link.socket = null;
			socket.sendClose(WebSocket.NORMAL_CLOSURE, "").exceptionally(e -> null);
			log.info("{} closed: {}", of(userId), why);
		}
	}

	private String of(long userId) {
		return access.broker().name() + " price stream of user " + userId;
	}

	/** The innermost cause, as "Class: message" (a login never appears: it is only in the address, which is not logged). */
	private static String cause(Throwable error) {
		Throwable root = error;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		return root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage());
	}

	private static boolean isRefused(Throwable error) {
		String text = String.valueOf(error.getMessage()) + (error.getCause() == null ? "" : error.getCause().getMessage());
		return text.contains("403") || text.contains("401");
	}
}
