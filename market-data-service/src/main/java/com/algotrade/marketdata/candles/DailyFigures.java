package com.algotrade.marketdata.candles;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.port.CandleHistory;

/**
 * Something about each instrument that holds for a whole day, worked out from its closed daily candles: read once
 * in the background with the asking user's login and kept. Past days are stored by {@link HistoricalService}, so an
 * instrument costs one historical request the first time and one a day after.
 * <p>
 * {@link #of} never waits: it answers what is known and queues the rest. A read that fails is tried again after
 * {@link #RETRY_AFTER}.
 */
public class DailyFigures<T> {

	private static final Logger log = LoggerFactory.getLogger(DailyFigures.class);

	static final Duration RETRY_AFTER = Duration.ofMinutes(1);

	private final CandleHistory history;
	private final int days;
	private final Function<List<Candle>, Optional<T>> figure;
	private final Executor worker;
	private final Clock clock;
	/** Empty: read, and there is none (a new listing). */
	private final Map<String, Optional<T>> known = new ConcurrentHashMap<>();
	private final Map<String, Instant> failedAt = new ConcurrentHashMap<>();
	private final Set<String> queued = ConcurrentHashMap.newKeySet();
	private volatile LocalDate day;

	/**
	 * @param days   how many days back its candles are read, today not included
	 * @param worker runs the reads one after another (a single thread: the historical API allows 3 a second)
	 */
	public DailyFigures(CandleHistory history, int days, Function<List<Candle>, Optional<T>> figure, Executor worker, Clock clock) {
		this.history = history;
		this.days = days;
		this.figure = figure;
		this.worker = worker;
		this.clock = clock;
	}

	/** What is already known of these instruments; the rest are queued. */
	public Map<String, T> of(long userId, Collection<String> instruments) {
		roll();
		Instant now = clock.instant();
		Map<String, T> out = new HashMap<>();
		for (String instrument : instruments) {
			Optional<T> value = known.get(instrument);
			if (value != null) {
				value.ifPresent(v -> out.put(instrument, v));
				continue;
			}
			Instant failed = failedAt.get(instrument);
			if (failed != null && now.isBefore(failed.plus(RETRY_AFTER))) {
				continue;
			}
			if (queued.add(instrument)) {
				worker.execute(() -> load(userId, instrument));
			}
		}
		return out;
	}

	private void load(long userId, String instrument) {
		try {
			LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
			known.put(instrument, figure.apply(history.candles(userId, instrument, Interval.DAY,
					today.minusDays(days).atStartOfDay(), today.atStartOfDay(), false).candles()));
			failedAt.remove(instrument);
		} catch (MarketDataException e) {
			failedAt.put(instrument, clock.instant());
			log.debug("Daily candles of {} not read: {}", instrument, e.getMessage());
		} catch (RuntimeException e) {
			failedAt.put(instrument, clock.instant());
			log.warn("Daily candles of {} not read", instrument, e);
		} finally {
			queued.remove(instrument);
		}
	}

	/** A new day: one more day has closed. */
	private void roll() {
		LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
		if (!today.equals(day)) {
			synchronized (this) {
				if (!today.equals(day)) {
					known.clear();
					failedAt.clear();
					day = today;
				}
			}
		}
	}
}
