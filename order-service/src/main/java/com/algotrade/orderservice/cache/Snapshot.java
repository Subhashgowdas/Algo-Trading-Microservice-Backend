package com.algotrade.orderservice.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Read-mostly data held in memory whole, as one immutable value: loaded on first use, then again after
 * {@link #changed()} or once older than {@code maxAge} (which also catches a change made by hand in the
 * database). Readers never wait for each other; one loads at a time.
 */
public final class Snapshot<T> {

	private record Loaded<T>(T value, Instant at, long generation) {}

	private final Supplier<T> loader;
	private final Duration maxAge;
	private final Clock clock;
	private final AtomicLong generation = new AtomicLong();
	private volatile Loaded<T> current;

	public Snapshot(Supplier<T> loader, Duration maxAge, Clock clock) {
		this.loader = loader;
		this.maxAge = maxAge;
		this.clock = clock;
	}

	public T get() {
		Loaded<T> loaded = current;
		if (fresh(loaded)) {
			return loaded.value();
		}
		synchronized (this) {
			loaded = current;
			if (fresh(loaded)) {
				return loaded.value();
			}
			long at = generation.get();
			T value = loader.get();
			current = new Loaded<>(value, clock.instant(), at);
			return value;
		}
	}

	/**
	 * The data changed: the next read loads it again. Inside a transaction, also once it commits, so a load
	 * that read the old rows meanwhile is not kept.
	 */
	public void changed() {
		generation.incrementAndGet();
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					generation.incrementAndGet();
				}
			});
		}
	}

	private boolean fresh(Loaded<T> loaded) {
		return loaded != null && loaded.generation() == generation.get()
				&& clock.instant().isBefore(loaded.at().plus(maxAge));
	}
}
