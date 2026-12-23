package com.algotrade.marketdata.kite;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import com.algotrade.marketdata.kite.MarketDataException.Reason;

/**
 * Kite's per-API-key request limits (historical candles 3 a second, quotes 1 a second): callers
 * take turns, each waiting for its slot; one that would wait longer than {@code maxWait} is refused
 * RATE_LIMITED instead. Runs on virtual threads, so a wait holds no platform thread.
 */
public final class RateGate {

	/** Sleeps; replaced in tests. */
	public interface Sleeper {
		void sleep(long nanos) throws InterruptedException;
	}

	private final long spacingNanos;
	private final long maxWaitNanos;
	private final LongSupplier nanoTime;
	private final Sleeper sleeper;
	private final Map<String, long[]> nextSlot = new ConcurrentHashMap<>();

	public RateGate(int perSecond, Duration maxWait) {
		this(perSecond, maxWait, System::nanoTime, nanos -> Thread.sleep(Duration.ofNanos(nanos)));
	}

	RateGate(int perSecond, Duration maxWait, LongSupplier nanoTime, Sleeper sleeper) {
		if (perSecond < 1) {
			throw new IllegalArgumentException("A rate is at least 1 a second");
		}
		this.spacingNanos = 1_000_000_000L / perSecond;
		this.maxWaitNanos = maxWait.toNanos();
		this.nanoTime = nanoTime;
		this.sleeper = sleeper;
	}

	/** Waits for the next free slot of {@code key} (an API key). */
	public void acquire(String key) {
		long[] slot = nextSlot.computeIfAbsent(key, k -> new long[] { Long.MIN_VALUE });
		long wait;
		synchronized (slot) {
			long now = nanoTime.getAsLong();
			long at = slot[0] == Long.MIN_VALUE || slot[0] < now ? now : slot[0];
			wait = at - now;
			if (wait > maxWaitNanos) {
				throw new MarketDataException(Reason.RATE_LIMITED,
						"Kite's request limit is reached; try again in a few seconds.");
			}
			slot[0] = at + spacingNanos;
		}
		if (wait > 0) {
			try {
				sleeper.sleep(wait);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new MarketDataException(Reason.UNAVAILABLE, "Interrupted while waiting for Kite's request limit.");
			}
		}
	}
}
