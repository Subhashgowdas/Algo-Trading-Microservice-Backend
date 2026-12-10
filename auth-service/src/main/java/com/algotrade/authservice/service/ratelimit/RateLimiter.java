package com.algotrade.authservice.service.ratelimit;

import java.time.Duration;

/**
 * Fixed-window counters used for abuse protection (login, verification codes, per-IP limits).
 *
 * <p>Implementations must make "increment and start the window" atomic, so a counter can
 * never be left without an expiry (which would block its key forever).
 */
public interface RateLimiter {

	/** Counts one attempt against {@code key}; allowed while the count is within {@code limit}. */
	Decision tryAcquire(String key, int limit, Duration window);

	/** Reads the current count without counting an attempt. */
	Usage peek(String key);

	/** Clears the counter, e.g. after a successful login. */
	void reset(String key);

	record Decision(boolean allowed, long count, Duration retryAfter) {}

	record Usage(long count, Duration remaining) {
		public static final Usage NONE = new Usage(0, Duration.ZERO);
	}
}
