package com.algotrade.marketdata.ticker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.ticks.Mode;

/**
 * What each user wants streamed, from everything watching: open streams (for as long as they are
 * open) and recent reads (for {@code linger} after). A stream that closes also lingers, so a page
 * reload does not unsubscribe and subscribe again. The ticker subscribes the union, each
 * instrument in the fullest mode asked, the ones most relied on first ({@link Use}): a broker's socket may not
 * take them all.
 */
public class Subscriptions {

	/** @param first of {@code tokens}, those relied on. @param order of asking. @param until null: still open */
	private record Want(long userId, Map<Long, Mode> tokens, Set<Long> first, Use use, long order, Instant until) {

		Use useOf(long token) {
			return first.contains(token) ? Use.RELIED_ON : use;
		}

		Want lasting(Instant until) {
			return new Want(userId, tokens, first, use, order, until);
		}
	}

	private static final String STREAM = "stream:";
	private static final List<Use> BY_NEED = List.of(Use.RELIED_ON, Use.SHOWN, Use.READ);

	private final Map<String, Want> wants = new ConcurrentHashMap<>();
	private final AtomicLong asked = new AtomicLong();
	private final Duration linger;
	private final Clock clock;

	public Subscriptions(Duration linger, Clock clock) {
		this.linger = linger;
		this.clock = clock;
	}

	/** A stream opens: its instruments stay subscribed until {@link #close}. @return its id */
	public String open(long userId, Map<Long, Mode> tokens) {
		return open(userId, tokens, Set.of());
	}

	/** @param first the instruments of {@code tokens} the page relies on (it charts them) */
	public String open(long userId, Map<Long, Mode> tokens, Collection<Long> first) {
		String id = STREAM + UUID.randomUUID();
		wants.put(id, new Want(userId, ordered(tokens), Set.copyOf(first), Use.SHOWN, asked.incrementAndGet(), null));
		return id;
	}

	/** A stream now watches other instruments (an option chain moved its window). */
	public void update(String id, Map<Long, Mode> tokens) {
		wants.computeIfPresent(id, (k, w) -> new Want(w.userId(), ordered(tokens), w.first(), w.use(), w.order(), null));
	}

	/** A stream closed: its instruments linger. */
	public void close(String id) {
		Instant until = clock.instant().plus(linger);
		wants.computeIfPresent(id, (k, w) -> w.lasting(until));
	}

	/** A read: its instruments are subscribed for {@code linger}, so the next read comes from the stream. */
	public void touch(long userId, Map<Long, Mode> tokens) {
		touch(userId, tokens, Use.READ);
	}

	public void touch(long userId, Map<Long, Mode> tokens, Use use) {
		if (tokens.isEmpty() || use == Use.ONCE) {
			return;
		}
		Instant now = clock.instant();
		Want read = new Want(userId, ordered(tokens), Set.of(), use, asked.incrementAndGet(), now.plus(linger));
		wants.merge("read:" + use + ":" + userId, read, (old, fresh) -> {
			Map<Long, Mode> merged = new LinkedHashMap<>(fresh.tokens());
			if (old.until() != null && old.until().isAfter(now)) {
				old.tokens().forEach((t, m) -> merged.merge(t, m, Mode::max));
			}
			return new Want(userId, ordered(merged), Set.of(), use, fresh.order(), fresh.until());
		});
	}

	/**
	 * Each user's wanted instruments now, in the fullest mode asked and the most needed first; expired wants are
	 * dropped.
	 */
	public Map<Long, Map<Long, Mode>> desired() {
		Instant now = clock.instant();
		wants.entrySet().removeIf(e -> e.getValue().until() != null && !e.getValue().until().isAfter(now));
		List<Want> inOrder = wants.values().stream().sorted(Comparator.comparingLong(Want::order)).toList();
		Map<Long, Map<Long, Mode>> byUser = new HashMap<>();
		for (Use use : BY_NEED) {
			for (Want w : inOrder) {
				w.tokens().forEach((token, mode) -> {
					if (w.useOf(token) == use) {
						byUser.computeIfAbsent(w.userId(), u -> new LinkedHashMap<>()).merge(token, mode, Mode::max);
					}
				});
			}
		}
		return byUser;
	}

	/** Open streams of a user (for the per-user limit). */
	public long openStreams(long userId) {
		return wants.entrySet().stream()
				.filter(e -> e.getKey().startsWith(STREAM) && e.getValue().userId() == userId && e.getValue().until() == null)
				.count();
	}

	private static Map<Long, Mode> ordered(Map<Long, Mode> tokens) {
		return Collections.unmodifiableMap(new LinkedHashMap<>(tokens));
	}
}
