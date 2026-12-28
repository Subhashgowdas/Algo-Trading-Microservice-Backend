package com.algotrade.marketdata.ticker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Sessions;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.QuoteSource;
import com.algotrade.marketdata.ticks.TickBook;

/**
 * Keeps the prices moving that do not fit on a broker's socket ({@link Ticker#left}): every {@code every}, the ones
 * read longest ago are asked from the quote API, one request at a time, while their exchange is open. They are a
 * few seconds behind, and marked so (source REST).
 */
public class OverflowReader {

	private static final Logger log = LoggerFactory.getLogger(OverflowReader.class);

	private final Ticker ticker;
	private final QuoteSource source;
	private final InstrumentCatalog index;
	private final Sessions sessions;
	private final TickBook book;
	private final Duration every;
	private final Executor worker;
	private final Clock clock;
	private final Map<Long, Instant> nextAt = new ConcurrentHashMap<>();
	private final Set<Long> reading = ConcurrentHashMap.newKeySet();

	/** @param worker background work, see {@link com.algotrade.marketdata.broker.BackgroundWork} */
	public OverflowReader(Ticker ticker, QuoteSource source, InstrumentCatalog index, Sessions sessions, TickBook book,
			Duration every, Executor worker, Clock clock) {
		this.ticker = ticker;
		this.source = source;
		this.index = index;
		this.sessions = sessions;
		this.book = book;
		this.every = every;
		this.worker = worker;
		this.clock = clock;
	}

	/** Run every second. */
	public void tick() {
		Instant now = clock.instant();
		ticker.left().forEach((userId, left) -> {
			if (now.isBefore(nextAt.getOrDefault(userId, Instant.EPOCH))) {
				return;
			}
			List<Instrument> next = left.keySet().stream().map(index::byToken).flatMap(Optional::stream)
					.filter(i -> sessions.moving(i.exchange(), now))
					.sorted(Comparator.comparing(i -> readAt(i.token()))).limit(source.perRequest()).toList();
			if (next.isEmpty() || !reading.add(userId)) {
				return;
			}
			nextAt.put(userId, now.plus(every));
			worker.execute(() -> read(userId, new ArrayList<>(next)));
		});
	}

	private Instant readAt(long token) {
		return book.get(token).map(e -> e.tick().receivedAt()).orElse(Instant.EPOCH);
	}

	private void read(long userId, List<Instrument> instruments) {
		try {
			source.quotes(userId, instruments).forEach(book::put);
		} catch (MarketDataException e) {
			log.debug("Prices beyond the stream not read: {}", e.getMessage());
		} catch (RuntimeException e) {
			log.warn("Prices beyond the stream not read", e);
		} finally {
			reading.remove(userId);
		}
	}
}
