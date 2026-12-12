package com.algotrade.authservice.service.ratelimit;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Test double: counts per key, windows never expire on their own. */
public class InMemoryRateLimiter implements RateLimiter {

	private final Map<String, Long> counts = new HashMap<>();
	private final Map<String, Duration> windows = new HashMap<>();

	@Override
	public Decision tryAcquire(String key, int limit, Duration window) {
		long count = counts.merge(key, 1L, Long::sum);
		windows.putIfAbsent(key, window);
		return new Decision(count <= limit, count, windows.get(key));
	}

	@Override
	public Usage peek(String key) {
		Long count = counts.get(key);
		return count == null ? Usage.NONE : new Usage(count, windows.get(key));
	}

	@Override
	public void reset(String key) {
		counts.remove(key);
		windows.remove(key);
	}

	public long count(String key) {
		return counts.getOrDefault(key, 0L);
	}
}
