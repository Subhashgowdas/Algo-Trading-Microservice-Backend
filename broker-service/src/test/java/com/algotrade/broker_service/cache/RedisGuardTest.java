package com.algotrade.broker_service.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class RedisGuardTest {

	@Test
	void failuresBecomeEmptyAndThenRedisIsNotTriedAtAll() {
		RedisGuard guard = new RedisGuard();
		AtomicInteger calls = new AtomicInteger();

		for (int i = 0; i < 10; i++) {
			assertThat(guard.get("GET", () -> {
				calls.incrementAndGet();
				throw new IllegalStateException("connection refused");
			})).isEmpty();
		}

		assertThat(guard.isAvailable()).isFalse();
		assertThat(calls.get()).isLessThan(10); // the breaker opened and skipped the rest
		assertThat(guard.run("SET", () -> { })).isFalse();
	}
}
