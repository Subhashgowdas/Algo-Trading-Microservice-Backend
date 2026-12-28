package com.algotrade.marketdata.ticks;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The latest tick of every instrument, by the broker's token, each with a sequence number: a stream sends
 * only what changed since the number it last sent. Every write is a merge ({@link Tick#over}).
 * Market data is the same for every user of one broker, so one book serves all (each read is
 * still made with the reader's own login).
 */
public final class TickBook {

	/** A tick and when (in writes) it was written. */
	public record Entry(Tick tick, long seq) {}

	private final Map<Long, Entry> latest = new ConcurrentHashMap<>();
	private final AtomicLong seq = new AtomicLong();

	public void put(Tick tick) {
		latest.compute(tick.token(), (token, old) -> new Entry(tick.over(old == null ? null : old.tick()), seq.incrementAndGet()));
	}

	public Optional<Entry> get(long token) {
		return Optional.ofNullable(latest.get(token));
	}

	/** The last sequence number written. */
	public long seq() {
		return seq.get();
	}

	public int size() {
		return latest.size();
	}
}
