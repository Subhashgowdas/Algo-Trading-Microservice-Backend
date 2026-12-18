package com.algotrade.broker_service.cache;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;

/**
 * Every optional Redis call (the L2 cache, pub/sub, job locks) goes through here. Redis is a speed-up,
 * not a dependency: when it fails, the call returns "nothing" and the caller falls back to its
 * in-memory cache and PostgreSQL. After repeated failures the breaker opens and Redis is not even
 * tried for {@link #OPEN_FOR}, so a Redis outage costs no request its 2-second timeout.
 * <p>
 * Not for features that cannot work without Redis (the broker-login state): those call Redis directly.
 */
@Component
public class RedisGuard {

	private static final Logger log = LoggerFactory.getLogger(RedisGuard.class);
	static final Duration OPEN_FOR = Duration.ofSeconds(30);

	private final CircuitBreaker breaker;

	public RedisGuard() {
		this.breaker = CircuitBreaker.of("redis", CircuitBreakerConfig.custom()
				.slidingWindowType(SlidingWindowType.COUNT_BASED)
				.slidingWindowSize(20)
				.minimumNumberOfCalls(5)
				.failureRateThreshold(50)
				.waitDurationInOpenState(OPEN_FOR)
				.permittedNumberOfCallsInHalfOpenState(2)
				.build());
		breaker.getEventPublisher().onStateTransition(event -> {
			switch (event.getStateTransition().getToState()) {
				case OPEN -> log.warn("Redis is failing: serving from memory and PostgreSQL; retrying in {}s",
						OPEN_FOR.toSeconds());
				case CLOSED -> log.info("Redis is back: L2 cache and invalidation messages resumed");
				default -> { }
			}
		});
	}

	/** Runs a Redis read; empty when it failed, returned null, or Redis is considered down. */
	public <T> Optional<T> get(String operation, Supplier<T> call) {
		if (!breaker.tryAcquirePermission()) {
			return Optional.empty();
		}
		long start = System.nanoTime();
		try {
			T result = call.get();
			breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
			return Optional.ofNullable(result);
		} catch (RuntimeException ex) {
			breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, ex);
			log.debug("Redis {} failed: {}", operation, ex.toString());
			return Optional.empty();
		}
	}

	/** Runs a Redis write; false when it failed or Redis is considered down. */
	public boolean run(String operation, Runnable call) {
		return get(operation, () -> {
			call.run();
			return Boolean.TRUE;
		}).isPresent();
	}

	/** False while the breaker is open (Redis recently failing). */
	public boolean isAvailable() {
		return breaker.getState() != CircuitBreaker.State.OPEN;
	}
}
