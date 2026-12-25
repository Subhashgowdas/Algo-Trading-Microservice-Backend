package com.algotrade.marketdata.api;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.candles.LiveCandles;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.kite.MarketDataException.Reason;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.OptionChainService.Chain;
import com.algotrade.marketdata.options.OptionChainService.Window;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.TickStream;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;

import jakarta.annotation.PreDestroy;

/**
 * Server-sent event streams to the browser, two kinds:
 * <ul>
 *   <li><b>Ticks</b>: {@code snapshot} first (every instrument), then {@code ticks} with only the
 *       instruments that changed, at most every {@code push-every}; with a candle interval also
 *       {@code candles}, the candle now forming of each changed instrument.</li>
 *   <li><b>Option chain</b>: {@code chain} first, then again at most every {@code chain-push-every}
 *       when any of its instruments changed. When the money moves to another strike, the window
 *       moves with it (and so do the subscriptions).</li>
 * </ul>
 * Ticks are coalesced: a slow client gets the latest state, never a backlog. Every
 * {@code keep-alive-every} each stream gets a {@code status} event (whether the user's ticker socket
 * is up). A stream that ends (client gone, timeout) lets its instruments linger, then they are
 * unsubscribed.
 */
public class StreamHub {

	private static final Logger log = LoggerFactory.getLogger(StreamHub.class);

	public record Status(boolean streaming, int subscribed, Instant at) {}

	public record CandleView(String instrument, String interval, Candle candle) {}

	private abstract static class Stream {
		final String id;
		final long userId;
		final SseEmitter emitter;
		final AtomicBoolean busy = new AtomicBoolean();
		volatile Instant lastSent;

		Stream(String id, long userId, SseEmitter emitter, Instant now) {
			this.id = id;
			this.userId = userId;
			this.emitter = emitter;
			this.lastSent = now;
		}
	}

	private static final class TicksStream extends Stream {
		final Map<Long, Instrument> instruments;
		final Map<Long, Long> sentSeq = new HashMap<>();
		final Interval candles;

		TicksStream(String id, long userId, SseEmitter emitter, Instant now, Map<Long, Instrument> instruments,
				Interval candles) {
			super(id, userId, emitter, now);
			this.instruments = instruments;
			this.candles = candles;
		}
	}

	private static final class ChainStream extends Stream {
		volatile Window window;
		long lastSeq;
		Instant lastBuilt = Instant.EPOCH;

		ChainStream(String id, long userId, SseEmitter emitter, Instant now, Window window) {
			super(id, userId, emitter, now);
			this.window = window;
		}
	}

	private final QuoteSnapshot quotes;
	private final TickBook book;
	private final TickStream ticker;
	private final Subscriptions subscriptions;
	private final OptionChainService chains;
	private final LiveCandles live;
	private final MarketDataProperties.Stream settings;
	private final Clock clock;
	private final Map<String, Stream> streams = new ConcurrentHashMap<>();
	private final ExecutorService senders = Executors.newVirtualThreadPerTaskExecutor();

	public StreamHub(QuoteSnapshot quotes, TickBook book, TickStream ticker, Subscriptions subscriptions,
			OptionChainService chains, LiveCandles live, MarketDataProperties.Stream settings, Clock clock) {
		this.quotes = quotes;
		this.book = book;
		this.ticker = ticker;
		this.subscriptions = subscriptions;
		this.chains = chains;
		this.live = live;
		this.settings = settings;
		this.clock = clock;
	}

	/**
	 * A tick stream. The first read happens before the stream opens, so a missing login or an
	 * unknown instrument is an ordinary error answer.
	 */
	public SseEmitter ticks(long userId, List<Instrument> instruments, Mode mode, Interval candles) {
		if (instruments.isEmpty() || instruments.size() > settings.maxInstruments()) {
			throw MarketDataException.invalid("A stream takes 1 to " + settings.maxInstruments() + " instruments.");
		}
		if (candles != null && candles.isDay()) {
			throw MarketDataException.invalid("Stream candles are intraday (minute to 60minute); the day candle is the tick's OHLC.");
		}
		limit(userId);
		Map<Long, Tick> first = quotes.read(userId, instruments, mode);
		Map<Long, Instrument> byToken = new LinkedHashMap<>();
		Map<Long, Mode> tokens = new LinkedHashMap<>();
		instruments.forEach(i -> {
			byToken.put(i.token(), i);
			tokens.put(i.token(), mode);
		});
		String id = subscriptions.open(userId, tokens);
		SseEmitter emitter = emitter(id);
		TicksStream stream = new TicksStream(id, userId, emitter, clock.instant(), Map.copyOf(byToken), candles);
		List<QuoteView> snapshot = new ArrayList<>();
		for (Instrument i : instruments) {
			book.get(i.token()).ifPresent(e -> stream.sentSeq.put(i.token(), e.seq()));
			Tick t = first.get(i.token());
			if (t != null) {
				snapshot.add(QuoteView.of(i, t));
			}
		}
		streams.put(id, stream);
		send(stream, "snapshot", snapshot);
		return emitter;
	}

	/** An option-chain stream; the first chain is read (and checked) before it opens. */
	public SseEmitter chain(long userId, String exchange, String underlying, java.time.LocalDate expiry, Integer strikes) {
		limit(userId);
		OptionChainService.Read first = chains.read(userId, exchange, underlying, expiry, strikes);
		String id = subscriptions.open(userId, tokens(first.window()));
		SseEmitter emitter = emitter(id);
		ChainStream stream = new ChainStream(id, userId, emitter, clock.instant(), first.window());
		stream.lastSeq = maxSeq(first.window());
		stream.lastBuilt = clock.instant();
		streams.put(id, stream);
		send(stream, "chain", first.chain());
		return emitter;
	}

	public long open(long userId) {
		return streams.values().stream().filter(s -> s.userId == userId).count();
	}

	@Scheduled(fixedDelayString = "${app.stream.push-every:250ms}")
	public void push() {
		Instant now = clock.instant();
		for (Stream s : streams.values()) {
			if (s.busy.get()) {
				continue; // still sending the last update: this one folds into the next
			}
			try {
				if (s instanceof TicksStream t) {
					pushTicks(t);
				} else if (s instanceof ChainStream c) {
					pushChain(c, now);
				}
				if (!s.busy.get() && !now.isBefore(s.lastSent.plus(settings.keepAliveEvery()))) {
					send(s, "status", new Status(ticker.isConnected(s.userId), ticker.subscribed(s.userId), now));
				}
			} catch (RuntimeException e) {
				log.warn("Stream {} could not be updated: {}", s.id, e.toString());
			}
		}
	}

	@PreDestroy
	public void stop() {
		streams.values().forEach(s -> s.emitter.complete());
		senders.shutdownNow();
	}

	// ---------------------------------------------------------------- pushing

	private void pushTicks(TicksStream s) {
		List<QuoteView> changed = new ArrayList<>();
		List<CandleView> candles = new ArrayList<>();
		s.instruments.forEach((token, instrument) -> {
			var entry = book.get(token);
			if (entry.isEmpty()) {
				return;
			}
			long seq = entry.get().seq();
			Long sent = s.sentSeq.get(token);
			if (sent != null && seq <= sent) {
				return;
			}
			s.sentSeq.put(token, seq);
			changed.add(QuoteView.of(instrument, entry.get().tick()));
			if (s.candles != null) {
				live.forming(token, instrument.exchange(), s.candles)
						.ifPresent(c -> candles.add(new CandleView(instrument.instrument(), s.candles.wire(), c)));
			}
		});
		if (changed.isEmpty()) {
			return;
		}
		Map<String, Object> events = new LinkedHashMap<>();
		events.put("ticks", changed);
		if (!candles.isEmpty()) {
			events.put("candles", candles);
		}
		sendAll(s, events);
	}

	private void pushChain(ChainStream s, Instant now) {
		if (now.isBefore(s.lastBuilt.plus(settings.chainPushEvery()))) {
			return;
		}
		Window w = s.window;
		long seq = maxSeq(w);
		if (seq <= s.lastSeq) {
			return;
		}
		s.lastSeq = seq;
		s.lastBuilt = now;
		Chain chain = chains.build(s.userId, w, ticksOf(w));
		if (chain.atmStrike() != null && chain.atmStrike().compareTo(w.atm()) != 0 && chain.spot() != null) {
			// the money moved: centre the window on it and stream the new strikes
			Window moved = chains.window(s.userId, w.exchange(), w.underlying(), w.expiry(), w.strikes(), chain.spot());
			s.window = moved;
			subscriptions.update(s.id, tokens(moved));
			chain = chains.build(s.userId, moved, ticksOf(moved));
		}
		send(s, "chain", chain);
	}

	private Map<Long, Tick> ticksOf(Window w) {
		Map<Long, Tick> ticks = new HashMap<>();
		for (Instrument i : w.all()) {
			book.get(i.token()).ifPresent(e -> ticks.put(i.token(), e.tick()));
		}
		return ticks;
	}

	private long maxSeq(Window w) {
		long max = 0;
		for (Instrument i : w.all()) {
			var e = book.get(i.token());
			if (e.isPresent() && e.get().seq() > max) {
				max = e.get().seq();
			}
		}
		return max;
	}

	private static Map<Long, Mode> tokens(Window w) {
		Map<Long, Mode> tokens = new LinkedHashMap<>();
		tokens.put(w.spot().token(), Mode.QUOTE);
		w.legs().forEach(i -> tokens.put(i.token(), Mode.FULL));
		return tokens;
	}

	// ---------------------------------------------------------------- sending

	private void send(Stream s, String name, Object data) {
		Map<String, Object> one = new LinkedHashMap<>();
		one.put(name, data);
		sendAll(s, one);
	}

	/** Sends events in order on a virtual thread; one send at a time per stream. */
	private void sendAll(Stream s, Map<String, Object> events) {
		if (!s.busy.compareAndSet(false, true)) {
			return;
		}
		senders.execute(() -> {
			try {
				for (Map.Entry<String, Object> e : events.entrySet()) {
					s.emitter.send(SseEmitter.event().name(e.getKey()).data(e.getValue(), MediaType.APPLICATION_JSON));
				}
				s.lastSent = clock.instant();
			} catch (IOException | IllegalStateException e) {
				end(s.id); // the client is gone
			} finally {
				s.busy.set(false);
			}
		});
	}

	private SseEmitter emitter(String id) {
		SseEmitter emitter = new SseEmitter(settings.timeout().toMillis());
		emitter.onCompletion(() -> end(id));
		emitter.onTimeout(() -> end(id));
		emitter.onError(e -> end(id));
		return emitter;
	}

	private void end(String id) {
		Stream s = streams.remove(id);
		subscriptions.close(id);
		if (s != null) {
			try {
				s.emitter.complete();
			} catch (RuntimeException e) {
				// already closed
			}
		}
	}

	private void limit(long userId) {
		if (open(userId) >= settings.maxStreamsPerUser()) {
			throw new MarketDataException(Reason.LIMIT,
					"At most " + settings.maxStreamsPerUser() + " open streams per user; close one first.");
		}
	}
}
