package com.algotrade.marketdata.options;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.port.CandleHistory;

/**
 * Each contract's open interest at the last close, so a chain can show the day's OI change. Kite's ticks and
 * quotes carry only today's OI, so the previous day comes from Kite's daily candles (with OI), read once in
 * the background with the asking user's login and kept: past days are stored by {@link HistoricalService},
 * so a contract costs one historical request the first time and one a day after.
 * <p>
 * {@link #of} never waits: it answers what is known and queues the rest; the chain shows the change as soon
 * as the next push. A read that fails is tried again after {@link #RETRY_AFTER}.
 */
public class PreviousOi {

	private static final Logger log = LoggerFactory.getLogger(PreviousOi.class);

	/** Holidays and weekends: the last close is within this many days. */
	static final int LOOK_BACK_DAYS = 10;
	static final Duration RETRY_AFTER = Duration.ofMinutes(1);
	private static final long NONE = -1;

	private final CandleHistory history;
	private final Executor worker;
	private final Clock clock;
	private final Map<String, Long> known = new ConcurrentHashMap<>();
	private final Map<String, Instant> failedAt = new ConcurrentHashMap<>();
	private final Set<String> queued = ConcurrentHashMap.newKeySet();
	private volatile LocalDate day;

	/** @param worker runs the reads one after another (a single thread: the historical API allows 3 a second) */
	public PreviousOi(CandleHistory history, Executor worker, Clock clock) {
		this.history = history;
		this.worker = worker;
		this.clock = clock;
	}

	/** The last close's OI of each of {@code instruments} already known (none for a new contract); the rest are queued. */
	public Map<String, Long> of(long userId, Collection<String> instruments) {
		roll();
		Instant now = clock.instant();
		Map<String, Long> out = new HashMap<>();
		for (String instrument : instruments) {
			Long value = known.get(instrument);
			if (value != null) {
				if (value != NONE) {
					out.put(instrument, value);
				}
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
			List<Candle> days = history.candles(userId, instrument, Interval.DAY,
					today.minusDays(LOOK_BACK_DAYS).atStartOfDay(), today.atStartOfDay(), false).candles();
			Long oi = null;
			for (Candle c : days) {
				if (c.oi() != null) {
					oi = c.oi();
				}
			}
			known.put(instrument, oi == null ? NONE : oi);
			failedAt.remove(instrument);
		} catch (MarketDataException e) {
			failedAt.put(instrument, clock.instant());
			log.debug("Previous OI of {} not read: {}", instrument, e.getMessage());
		} catch (RuntimeException e) {
			failedAt.put(instrument, clock.instant());
			log.warn("Previous OI of {} not read", instrument, e);
		} finally {
			queued.remove(instrument);
		}
	}

	/** A new day: yesterday's closes are today's "previous". */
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
