package com.algotrade.marketdata.ticker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.algotrade.marketdata.ticks.Mode;

/**
 * What each user wants streamed, from everything watching: open streams (for as long as they are
 * open) and recent reads (for {@code linger} after). A stream that closes also lingers, so a page
 * reload does not unsubscribe and subscribe again. The ticker subscribes the union, each
 * instrument in the fullest mode asked.
 */
public class Subscriptions {

	private record Want(long userId, Map<Long, Mode> tokens, Instant until) {}

	private final Map<String, Want> wants = new ConcurrentHashMap<>();
	private final Duration linger;
	private final Clock clock;

	public Subscriptions(Duration linger, Clock clock) {
		this.linger = linger;
		this.clock = clock;
	}

	/** A stream opens: its instruments stay subscribed until {@link #close}. @return its id */
	public String open(long userId, Map<Long, Mode> tokens) {
		String id = "stream:" + UUID.randomUUID();
		wants.put(id, new Want(userId, Map.copyOf(tokens), null));
		return id;
	}

	/** A stream now watches other instruments (an option chain moved its window). */
	public void update(String id, Map<Long, Mode> tokens) {
		wants.computeIfPresent(id, (k, w) -> new Want(w.userId(), Map.copyOf(tokens), null));
	}

	/** A stream closed: its instruments linger. */
	public void close(String id) {
		Instant until = clock.instant().plus(linger);
		wants.computeIfPresent(id, (k, w) -> new Want(w.userId(), w.tokens(), until));
	}

	/** A read: its instruments are subscribed for {@code linger}, so the next read comes from the stream. */
	public void touch(long userId, Map<Long, Mode> tokens) {
		if (tokens.isEmpty()) {
			return;
		}
		Instant until = clock.instant().plus(linger);
		wants.merge("read:" + userId, new Want(userId, Map.copyOf(tokens), until), (old, now) -> {
			Map<Long, Mode> merged = new HashMap<>();
			if (old.until() != null && old.until().isAfter(clock.instant())) {
				merged.putAll(old.tokens());
			}
			now.tokens().forEach((t, m) -> merged.merge(t, m, Mode::max));
			return new Want(userId, Map.copyOf(merged), until);
		});
	}

	/** Each user's wanted instruments now, in the fullest mode asked; expired wants are dropped. */
	public Map<Long, Map<Long, Mode>> desired() {
		Instant now = clock.instant();
		wants.entrySet().removeIf(e -> e.getValue().until() != null && !e.getValue().until().isAfter(now));
		Map<Long, Map<Long, Mode>> byUser = new HashMap<>();
		for (Want w : wants.values()) {
			Map<Long, Mode> theirs = byUser.computeIfAbsent(w.userId(), u -> new LinkedHashMap<>());
			w.tokens().forEach((t, m) -> theirs.merge(t, m, Mode::max));
		}
		return byUser;
	}

	/** Open streams of a user (for the per-user limit). */
	public long openStreams(long userId) {
		return wants.entrySet().stream()
				.filter(e -> e.getKey().startsWith("stream:") && e.getValue().userId() == userId && e.getValue().until() == null)
				.count();
	}
}
