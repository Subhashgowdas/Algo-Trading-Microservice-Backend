package com.algotrade.orderservice.trading.stream;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.algotrade.orderservice.alerts.PriceAlertDtos.PriceAlertView;
import com.algotrade.orderservice.alerts.PriceAlertTold;
import com.algotrade.orderservice.config.TradingStreamProperties;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.trading.TradingChange;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

import jakarta.annotation.PreDestroy;

/**
 * Tells a user's open screens, the moment it is committed, which of their plans and orders changed, on the
 * side each screen works on. It says what changed, not how it is now: the screen reads that again, so a line
 * lost on the way never leaves it with a wrong order. Events: {@code ready} when the stream opens,
 * {@code changes} (several at once in a burst), {@code alerts} (price alerts that were crossed), {@code status} when
 * nothing happened for a while.
 * <p>
 * Each stream has a virtual thread of its own that waits for changes, so a slow client holds nobody up.
 */
@Component
public class TradingStream {

	/** One change; {@code type} is the journal's word for it. */
	public record Change(long planId, Long orderId, String type, Instant at) {}

	/** The stream is alive, and which side it is about. */
	public record Status(TradingMode mode, Instant at) {}

	/** A client this far behind is dropped: it opens a new stream and reads everything again. */
	private static final int MOST_WAITING = 1000;

	private static final class Client {
		final long userId;
		final TradingMode mode;
		final SseEmitter emitter;
		/** {@link Change}s and crossed {@link PriceAlertView}s, in their order. */
		final BlockingQueue<Record> waiting = new LinkedBlockingQueue<>(MOST_WAITING);
		volatile Thread sender;

		Client(long userId, TradingMode mode, SseEmitter emitter) {
			this.userId = userId;
			this.mode = mode;
			this.emitter = emitter;
		}
	}

	private final TradingStreamProperties settings;
	private final Clock clock;
	private final Set<Client> clients = ConcurrentHashMap.newKeySet();

	public TradingStream(TradingStreamProperties settings, Clock clock) {
		this.settings = settings;
		this.clock = clock;
	}

	/** A stream of the user's changes on {@code mode}'s side. */
	public SseEmitter open(long userId, TradingMode mode) {
		if (clients.stream().filter(c -> c.userId == userId).count() >= settings.maxPerUser()) {
			throw new TradingException(TradingError.STREAM_LIMIT, "At most " + settings.maxPerUser()
					+ " live streams per user; close a tab first.");
		}
		SseEmitter emitter = new SseEmitter(settings.timeout().toMillis());
		Client client = new Client(userId, mode, emitter);
		emitter.onCompletion(() -> end(client));
		emitter.onTimeout(() -> end(client));
		emitter.onError(e -> end(client));
		clients.add(client);
		client.sender = Thread.ofVirtual().name("trading-stream-" + userId).start(() -> serve(client));
		return emitter;
	}

	/** Runs where the change was committed, so the side bound there is the change's. */
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void on(TradingChange change) {
		tell(change.userId(), new Change(change.planId(), change.orderId(), change.type().name(), change.at()));
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
	public void on(PriceAlertTold told) {
		tell(told.userId(), told.alert());
	}

	private void tell(long userId, Record news) {
		TradingMode mode = ModeContext.require();
		for (Client client : clients) {
			if (client.userId == userId && client.mode == mode && !client.waiting.offer(news)) {
				end(client);
			}
		}
	}

	@PreDestroy
	public void stop() {
		clients.forEach(this::end);
	}

	private void serve(Client client) {
		try {
			send(client, "ready", new Status(client.mode, clock.instant()));
			while (clients.contains(client)) {
				Record next = client.waiting.poll(settings.keepAlive().toMillis(), TimeUnit.MILLISECONDS);
				if (next == null) {
					send(client, "status", new Status(client.mode, clock.instant()));
					continue;
				}
				List<Record> news = new ArrayList<>(List.of(next));
				client.waiting.drainTo(news);
				send(client, "changes", news, Change.class);
				send(client, "alerts", news, PriceAlertView.class);
			}
		} catch (IOException | IllegalStateException e) {
			end(client); // the client is gone
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt(); // ended
		}
	}

	/** The news of one kind, if there is any. */
	private static void send(Client client, String name, List<Record> news, Class<? extends Record> kind) throws IOException {
		List<Record> these = news.stream().filter(kind::isInstance).toList();
		if (!these.isEmpty()) {
			send(client, name, these);
		}
	}

	private static void send(Client client, String name, Object data) throws IOException {
		client.emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
	}

	private void end(Client client) {
		if (!clients.remove(client)) {
			return;
		}
		Thread sender = client.sender;
		if (sender != null && sender != Thread.currentThread()) {
			sender.interrupt();
		}
		try {
			client.emitter.complete();
		} catch (RuntimeException e) {
			// closed already
		}
	}
}
