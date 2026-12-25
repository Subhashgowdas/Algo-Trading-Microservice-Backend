package com.algotrade.marketdata.ticker;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.port.TickStream;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

import jakarta.annotation.PreDestroy;

/**
 * Kite ticker sockets, one per user who wants something streamed, opened with that user's own
 * login. Every second it brings each socket in line with {@link Subscriptions#desired()}: it opens
 * a socket when a user starts watching, subscribes and unsubscribes the difference, sets each
 * instrument's mode, and closes the socket when nothing is wanted. A socket that drops, or that sent
 * nothing (not even the heartbeat) for {@code silent-for}, is reopened with a growing pause (2 s up
 * to 60 s) and everything is subscribed again. Ticks go into the {@link TickBook} and to the
 * listeners (live candles).
 */
public class KiteTicker implements TickStream {

	/** Opens a socket; the JDK's in production, a fake in tests. */
	public interface Connector {
		CompletableFuture<WebSocket> connect(URI uri, WebSocket.Listener listener);
	}

	private static final Logger log = LoggerFactory.getLogger(KiteTicker.class);
	static final Duration FIRST_RETRY = Duration.ofSeconds(2);
	static final Duration LAST_RETRY = Duration.ofSeconds(60);
	/** Tokens per subscribe message. */
	static final int CHUNK = 200;

	private static final class Link {
		volatile WebSocket socket;
		volatile boolean connecting;
		volatile Instant connectedAt = Instant.EPOCH;
		volatile Instant lastMessage = Instant.EPOCH;
		volatile Instant nextAttempt = Instant.EPOCH;
		volatile Duration backoff = FIRST_RETRY;
		volatile boolean capWarned;
		final Map<Long, Mode> sent = new ConcurrentHashMap<>();
		CompletableFuture<?> sending = CompletableFuture.completedFuture(null);
	}

	private final KiteAccess kite;
	private final Subscriptions subscriptions;
	private final TickBook book;
	private final List<Consumer<Tick>> listeners;
	private final URI wsUrl;
	private final int maxTokens;
	private final Duration silentFor;
	private final Clock clock;
	private final Connector connector;
	private final Map<Long, Link> links = new ConcurrentHashMap<>();

	public KiteTicker(KiteAccess kite, Subscriptions subscriptions, TickBook book, List<Consumer<Tick>> listeners,
			URI wsUrl, int maxTokens, Duration silentFor, Clock clock, Connector connector) {
		this.kite = kite;
		this.subscriptions = subscriptions;
		this.book = book;
		this.listeners = List.copyOf(listeners);
		this.wsUrl = wsUrl;
		this.maxTokens = maxTokens;
		this.silentFor = silentFor;
		this.clock = clock;
		this.connector = connector;
	}

	/** The JDK WebSocket client, 10 s to connect. */
	public static Connector jdkConnector() {
		HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
		return (uri, l) -> http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(uri, l);
	}

	@Scheduled(fixedDelayString = "${app.kite.ticker-check-every:1000}")
	public void tick() {
		if (!kite.enabled()) {
			return;
		}
		Map<Long, Map<Long, Mode>> desired = subscriptions.desired();
		for (Long userId : List.copyOf(links.keySet())) {
			Map<Long, Mode> theirs = desired.get(userId);
			if (theirs == null || theirs.isEmpty()) {
				close(userId, "nothing is watched");
			}
		}
		Instant now = clock.instant();
		desired.forEach((userId, tokens) -> {
			if (tokens.isEmpty()) {
				return;
			}
			Link link = links.computeIfAbsent(userId, id -> new Link());
			WebSocket socket = link.socket;
			if (socket != null && !socket.isInputClosed()) {
				if (now.isAfter(link.lastMessage.plus(silentFor))) {
					log.warn("Kite ticker for user {} sent nothing for {} s; reopening", userId, silentFor.toSeconds());
					socket.abort();
					dropped(userId, link, "went silent");
					return;
				}
				sync(userId, link, capped(link, userId, tokens));
			} else {
				connectIfDown(userId, link, now);
			}
		});
	}

	/**
	 * Whether {@code token}'s tick in the book is from a socket that is open and subscribed to it now,
	 * so a read can use it without asking Kite again.
	 */
	public boolean isLive(long token) {
		Optional<TickBook.Entry> entry = book.get(token);
		if (entry.isEmpty() || !Tick.STREAM.equals(entry.get().tick().source())) {
			return false;
		}
		Instant received = entry.get().tick().receivedAt();
		for (Link link : links.values()) {
			WebSocket socket = link.socket;
			if (socket != null && !socket.isInputClosed() && link.sent.containsKey(token)
					&& !received.isBefore(link.connectedAt)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean isConnected(long userId) {
		Link link = links.get(userId);
		return link != null && link.socket != null && !link.socket.isInputClosed();
	}

	@Override
	public int subscribed(long userId) {
		Link link = links.get(userId);
		return link == null ? 0 : link.sent.size();
	}

	@PreDestroy
	public void stop() {
		for (Long userId : List.copyOf(links.keySet())) {
			close(userId, "shutting down");
		}
	}

	// ---------------------------------------------------------------- socket

	private Map<Long, Mode> capped(Link link, long userId, Map<Long, Mode> tokens) {
		if (tokens.size() <= maxTokens) {
			link.capWarned = false;
			return tokens;
		}
		if (!link.capWarned) {
			log.warn("User {} wants {} instruments streamed; Kite takes {} on a socket, the rest are not streamed",
					userId, tokens.size(), maxTokens);
			link.capWarned = true;
		}
		Map<Long, Mode> first = new LinkedHashMap<>();
		for (Map.Entry<Long, Mode> e : tokens.entrySet()) {
			if (first.size() == maxTokens) {
				break;
			}
			first.put(e.getKey(), e.getValue());
		}
		return first;
	}

	private void connectIfDown(long userId, Link link, Instant now) {
		if (link.connecting || now.isBefore(link.nextAttempt)) {
			return;
		}
		Optional<BrokerSession> session;
		try {
			session = kite.find(userId);
		} catch (RuntimeException e) {
			log.warn("Kite ticker for user {}: session cannot be read: {}", userId, e.getMessage());
			retryLater(link, now);
			return;
		}
		if (session.isEmpty()) {
			retryLater(link, now);
			return;
		}
		link.connecting = true;
		TickerListener listener = new TickerListener(userId, this::onTicks, () -> link.lastMessage = clock.instant(),
				why -> dropped(userId, link, why), clock);
		connector.connect(uri(session.get()), listener).whenComplete((socket, error) -> {
			link.connecting = false;
			if (error != null) {
				log.warn("Kite ticker for user {}: cannot connect ({}); next try in {} s", userId, cause(error),
						link.backoff.toSeconds());
				if (isRefused(error)) {
					kite.forget(userId); // perhaps a new login since: ask broker-service again
				}
				retryLater(link, clock.instant());
				return;
			}
			synchronized (link) {
				link.sent.clear();
				link.sending = CompletableFuture.completedFuture(null);
				link.connectedAt = clock.instant();
				link.lastMessage = link.connectedAt;
				link.socket = socket;
			}
			link.backoff = FIRST_RETRY;
			log.info("Kite ticker for user {} connected", userId);
			Map<Long, Mode> wanted = subscriptions.desired().get(userId);
			if (wanted != null && !wanted.isEmpty()) {
				sync(userId, link, capped(link, userId, wanted));
			}
		});
	}

	/** The innermost cause, as "Class: message" (a token never appears: it is only in the URL, which is not logged). */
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

	/** Sends the difference between what is subscribed and what is wanted. */
	private void sync(long userId, Link link, Map<Long, Mode> wanted) {
		synchronized (link) {
			WebSocket socket = link.socket;
			if (socket == null || socket.isOutputClosed()) {
				return;
			}
			List<Long> gone = link.sent.keySet().stream().filter(t -> !wanted.containsKey(t)).toList();
			List<Long> fresh = wanted.keySet().stream().filter(t -> !link.sent.containsKey(t)).toList();
			Map<Mode, List<Long>> modes = new EnumMap<>(Mode.class);
			wanted.forEach((t, m) -> {
				if (link.sent.get(t) != m) {
					modes.computeIfAbsent(m, k -> new ArrayList<>()).add(t);
				}
			});
			if (gone.isEmpty() && fresh.isEmpty() && modes.isEmpty()) {
				return;
			}
			for (List<Long> chunk : chunks(gone)) {
				send(link, socket, "{\"a\":\"unsubscribe\",\"v\":" + chunk + "}");
			}
			for (List<Long> chunk : chunks(fresh)) {
				send(link, socket, "{\"a\":\"subscribe\",\"v\":" + chunk + "}");
			}
			modes.forEach((mode, tokens) -> {
				for (List<Long> chunk : chunks(tokens)) {
					send(link, socket, "{\"a\":\"mode\",\"v\":[\"" + mode.wire() + "\"," + chunk + "]}");
				}
			});
			gone.forEach(link.sent::remove);
			link.sent.putAll(wanted);
			if (!gone.isEmpty() || !fresh.isEmpty()) {
				log.debug("Kite ticker for user {}: +{} -{} instruments, {} now", userId, fresh.size(), gone.size(),
						link.sent.size());
			}
		}
	}

	private static void send(Link link, WebSocket socket, String message) {
		link.sending = link.sending.thenCompose(x -> socket.sendText(message, true)).exceptionally(e -> null);
	}

	private static List<List<Long>> chunks(List<Long> tokens) {
		List<List<Long>> out = new ArrayList<>();
		for (int i = 0; i < tokens.size(); i += CHUNK) {
			out.add(tokens.subList(i, Math.min(tokens.size(), i + CHUNK)));
		}
		return out;
	}

	private void onTicks(List<Tick> ticks) {
		for (Tick tick : ticks) {
			book.put(tick);
			for (Consumer<Tick> listener : listeners) {
				try {
					listener.accept(tick);
				} catch (RuntimeException e) {
					log.warn("A tick listener failed: {}", e.toString());
				}
			}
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
		}
		log.warn("Kite ticker for user {} {}; reconnecting", userId, why);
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
			log.info("Kite ticker for user {} closed: {}", userId, why);
		}
	}

	/** wss://ws.kite.trade?api_key=…&amp;access_token=… (never logged: it carries the token). */
	private URI uri(BrokerSession session) {
		String query = "api_key=" + URLEncoder.encode(session.apiKey(), StandardCharsets.UTF_8) + "&access_token="
				+ URLEncoder.encode(session.accessToken(), StandardCharsets.UTF_8);
		String base = wsUrl.toString();
		return URI.create(base + (base.contains("?") ? "&" : "?") + query);
	}

	/** For status: tokens subscribed per user. */
	public Map<Long, Integer> subscribedByUser() {
		return links.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().sent.size()));
	}
}
