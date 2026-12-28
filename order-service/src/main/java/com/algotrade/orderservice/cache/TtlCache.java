package com.algotrade.orderservice.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Values kept for a while, per key, loaded once however many ask at the same time ("single flight"):
 * the first caller loads, the others wait for its answer. A load that throws keeps nothing, and every
 * waiting caller gets the exception. {@code keep} decides which answers are worth keeping (e.g. not a
 * list that is still loading); the others go to their caller only. A load that began before an
 * {@link #invalidate} or {@link #invalidateAll} is answered but not kept: it may have read the old data.
 */
public final class TtlCache<K, V> {

	private record Entry<V>(V value, Instant until) {}

	private final ConcurrentHashMap<K, Entry<V>> entries = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<K, CompletableFuture<V>> loading = new ConcurrentHashMap<>();
	private final AtomicLong generation = new AtomicLong();
	private final Duration ttl;
	private final int maxSize;
	private final Predicate<V> keep;
	private final Clock clock;

	public TtlCache(Duration ttl, int maxSize, Predicate<V> keep, Clock clock) {
		this.ttl = ttl;
		this.maxSize = maxSize;
		this.keep = keep;
		this.clock = clock;
	}

	/** Every answer kept. */
	public TtlCache(Duration ttl, int maxSize, Clock clock) {
		this(ttl, maxSize, value -> true, clock);
	}

	/** The kept value, or {@code loader}'s (one load per key at a time). */
	public V get(K key, Function<K, V> loader) {
		Optional<V> kept = peek(key);
		if (kept.isPresent()) {
			return kept.get();
		}
		CompletableFuture<V> mine = new CompletableFuture<>();
		CompletableFuture<V> running = loading.putIfAbsent(key, mine);
		if (running != null) {
			return join(running);
		}
		long started = generation.get();
		try {
			V value = loader.apply(key);
			if (value != null && keep.test(value) && generation.get() == started) {
				put(key, value);
			}
			mine.complete(value);
			return value;
		} catch (RuntimeException | Error e) {
			mine.completeExceptionally(e);
			throw e;
		} finally {
			loading.remove(key, mine);
		}
	}

	/** The kept value, if it has not expired. */
	public Optional<V> peek(K key) {
		Entry<V> e = entries.get(key);
		if (e == null) {
			return Optional.empty();
		}
		if (!clock.instant().isBefore(e.until())) {
			entries.remove(key, e);
			return Optional.empty();
		}
		return Optional.of(e.value());
	}

	public void put(K key, V value) {
		Instant now = clock.instant();
		if (entries.size() >= maxSize) {
			entries.values().removeIf(e -> !now.isBefore(e.until()));
			if (entries.size() >= maxSize) {
				entries.clear(); // rare: everything is new; start again rather than grow
			}
		}
		entries.put(key, new Entry<>(value, now.plus(ttl)));
	}

	public void invalidate(K key) {
		generation.incrementAndGet();
		entries.remove(key);
	}

	public void invalidateAll() {
		generation.incrementAndGet();
		entries.clear();
	}

	public int size() {
		return entries.size();
	}

	private static <V> V join(CompletableFuture<V> running) {
		try {
			return running.join();
		} catch (CompletionException e) {
			if (e.getCause() instanceof RuntimeException r) {
				throw r;
			}
			if (e.getCause() instanceof Error err) {
				throw err;
			}
			throw e;
		}
	}
}
