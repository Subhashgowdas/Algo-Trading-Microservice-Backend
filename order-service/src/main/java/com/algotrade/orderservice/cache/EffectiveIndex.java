package com.algotrade.orderservice.cache;

import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Values that take effect at a time and are replaced by a later one (charge rates, contract multipliers,
 * freeze limits): per key, every value by its start, so "what is in force at t" is one
 * {@link TreeMap#floorEntry}, O(log n), and no database query. Immutable: rebuilt whole after a change.
 */
public final class EffectiveIndex<K, V> {

	private static final EffectiveIndex<?, ?> EMPTY = new EffectiveIndex<>(Map.of());

	private final Map<K, NavigableMap<Instant, V>> byKey;

	private EffectiveIndex(Map<K, NavigableMap<Instant, V>> byKey) {
		this.byKey = byKey;
	}

	@SuppressWarnings("unchecked")
	public static <K, V> EffectiveIndex<K, V> empty() {
		return (EffectiveIndex<K, V>) EMPTY;
	}

	/**
	 * @param later of two values with the same key and start, the greater wins (e.g. by id: the one added last)
	 */
	public static <K, V> EffectiveIndex<K, V> of(Collection<V> values, Function<V, K> key, Function<V, Instant> from,
			Comparator<V> later) {
		Map<K, NavigableMap<Instant, V>> byKey = new HashMap<>();
		for (V value : values) {
			byKey.computeIfAbsent(key.apply(value), k -> new TreeMap<>())
					.merge(from.apply(value), value, (kept, next) -> later.compare(next, kept) > 0 ? next : kept);
		}
		byKey.replaceAll((k, starts) -> Collections.unmodifiableNavigableMap(starts));
		return new EffectiveIndex<>(Map.copyOf(byKey));
	}

	/** The value of {@code key} in force at {@code at}: the latest that started by then. */
	public Optional<V> at(K key, Instant at) {
		NavigableMap<Instant, V> starts = byKey.get(key);
		if (starts == null) {
			return Optional.empty();
		}
		Map.Entry<Instant, V> entry = starts.floorEntry(at);
		return entry == null ? Optional.empty() : Optional.of(entry.getValue());
	}

	/** How many keys have a value. */
	public int size() {
		return byKey.size();
	}
}
