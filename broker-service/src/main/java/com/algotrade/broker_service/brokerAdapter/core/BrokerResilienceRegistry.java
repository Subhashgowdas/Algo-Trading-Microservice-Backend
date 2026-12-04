package com.algotrade.broker_service.brokerAdapter.core;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.algotrade.broker_service.brokerAdapter.core.CompiledBrokerConfig.RateLimitBucket;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

/**
 * Dynamic, per-broker Resilience4j orchestrator driven by {@link CompiledBrokerConfig}.
 *
 * Isolation & safety guarantees:
 *  - Per-broker CircuitBreaker: an outage on one broker never blocks trading on others.
 *  - Strict fault classification: ONLY infrastructure failures ({@link BrokerException#tripsCircuitBreaker()})
 *    record as CircuitBreaker failures; user/business rejections (insufficient margin, expired token,
 *    validation errors, RMS blocks) are ignored.
 *  - Dynamic DB-driven RateLimiters: each (broker, RateLimitBucket) gets its own limiter sized from
 *    {@code broker_metadata.rate_limits}, and updates live if metadata is refreshed.
 *  - Mutating writes ({@link #executeWrite}) NEVER retry; idempotent reads ({@link #executeRead})
 *    retry only on transient read-safe faults ({@link BrokerException#isRetryableOnRead()}).
 */
@Component
public class BrokerResilienceRegistry {

	private static final Logger log = LoggerFactory.getLogger(BrokerResilienceRegistry.class);

	private final CircuitBreakerRegistry circuitBreakerRegistry;
	private final RateLimiterRegistry rateLimiterRegistry;
	private final RetryRegistry retryRegistry;

	private final CircuitBreakerConfig defaultCbConfig;
	private final RetryConfig defaultReadRetryConfig;
	private final Duration orderRateLimitTimeout;
	private final Duration readRateLimitTimeout;

	private final ConcurrentMap<String, CircuitBreaker> brokerCircuitBreakers = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, RateLimiter> brokerRateLimiters = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, Integer> activeRateLimits = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, Retry> brokerReadRetries = new ConcurrentHashMap<>();

	public BrokerResilienceRegistry(
			ObjectProvider<CircuitBreakerRegistry> cbRegistryProvider,
			ObjectProvider<RateLimiterRegistry> rlRegistryProvider,
			ObjectProvider<RetryRegistry> retryRegistryProvider,
			@Value("${app.resilience.cb.sliding-window-size:20}") int cbSlidingWindowSize,
			@Value("${app.resilience.cb.minimum-calls:10}") int cbMinimumCalls,
			@Value("${app.resilience.cb.failure-rate-threshold:50}") float cbFailureRateThreshold,
			@Value("${app.resilience.cb.slow-call-duration-ms:2000}") long cbSlowCallDurationMs,
			@Value("${app.resilience.cb.slow-call-rate-threshold:80}") float cbSlowCallRateThreshold,
			@Value("${app.resilience.cb.wait-open-seconds:15}") long cbWaitOpenSeconds,
			@Value("${app.resilience.cb.half-open-calls:5}") int cbHalfOpenCalls,
			@Value("${app.resilience.rl.order-timeout-ms:0}") long orderRateLimitTimeoutMs,
			@Value("${app.resilience.rl.read-timeout-ms:100}") long readRateLimitTimeoutMs,
			@Value("${app.resilience.retry.read-max-attempts:2}") int readRetryMaxAttempts,
			@Value("${app.resilience.retry.read-wait-ms:150}") long readRetryWaitMs) {

		this.defaultCbConfig = CircuitBreakerConfig.custom()
				.slidingWindowType(SlidingWindowType.COUNT_BASED)
				.slidingWindowSize(cbSlidingWindowSize)
				.minimumNumberOfCalls(cbMinimumCalls)
				.failureRateThreshold(cbFailureRateThreshold)
				.slowCallDurationThreshold(Duration.ofMillis(cbSlowCallDurationMs))
				.slowCallRateThreshold(cbSlowCallRateThreshold)
				.waitDurationInOpenState(Duration.ofSeconds(cbWaitOpenSeconds))
				.permittedNumberOfCallsInHalfOpenState(cbHalfOpenCalls)
				.automaticTransitionFromOpenToHalfOpenEnabled(true)
				.recordException(BrokerResilienceRegistry::shouldTripCircuitBreaker)
				.build();

		this.defaultReadRetryConfig = RetryConfig.custom()
				.maxAttempts(Math.max(1, readRetryMaxAttempts))
				.waitDuration(Duration.ofMillis(Math.max(10L, readRetryWaitMs)))
				.retryOnException(BrokerResilienceRegistry::shouldRetryRead)
				.build();

		this.orderRateLimitTimeout = Duration.ofMillis(Math.max(0L, orderRateLimitTimeoutMs));
		this.readRateLimitTimeout = Duration.ofMillis(Math.max(0L, readRateLimitTimeoutMs));

		this.circuitBreakerRegistry = cbRegistryProvider.getIfAvailable(
				() -> CircuitBreakerRegistry.of(this.defaultCbConfig));
		this.rateLimiterRegistry = rlRegistryProvider.getIfAvailable(RateLimiterRegistry::ofDefaults);
		this.retryRegistry = retryRegistryProvider.getIfAvailable(
				() -> RetryRegistry.of(this.defaultReadRetryConfig));
	}

	// ───────────────────────────────────────────────────────────────
	// Execution Guards (Writes = No Retry, Reads = Safe Retry)
	// ───────────────────────────────────────────────────────────────

	/**
	 * Executes a mutating broker operation (POST/PUT/DELETE) protected by per-broker
	 * RateLimiter and CircuitBreaker. Never retries automatically.
	 */
	public <T> T executeWrite(
			CompiledBrokerConfig config,
			RateLimitBucket bucket,
			String correlationId,
			Supplier<T> action) {

		String broker = config.brokerCode();
		CircuitBreaker cb = getOrCreateCircuitBreaker(broker);
		RateLimiter rl = getOrCreateRateLimiter(config, bucket);

		Supplier<T> decorated = RateLimiter.decorateSupplier(rl, CircuitBreaker.decorateSupplier(cb, action));
		return invokeWithCanonicalTranslation(decorated, broker, bucket, correlationId);
	}

	/**
	 * Executes an idempotent read operation (GET) protected by per-broker Retry,
	 * RateLimiter, and CircuitBreaker.
	 */
	public <T> T executeRead(
			CompiledBrokerConfig config,
			RateLimitBucket bucket,
			String correlationId,
			Supplier<T> action) {

		String broker = config.brokerCode();
		CircuitBreaker cb = getOrCreateCircuitBreaker(broker);
		RateLimiter rl = getOrCreateRateLimiter(config, bucket);
		Retry retry = getOrCreateReadRetry(broker);

		Supplier<T> decorated = Retry.decorateSupplier(
				retry,
				RateLimiter.decorateSupplier(rl, CircuitBreaker.decorateSupplier(cb, action))
				);
		return invokeWithCanonicalTranslation(decorated, broker, bucket, correlationId);
	}

	// ───────────────────────────────────────────────────────────────
	// Observability & Operational Controls
	// ───────────────────────────────────────────────────────────────

	public CircuitBreaker.State getCircuitBreakerState(String brokerCode) {
		return getOrCreateCircuitBreaker(normalize(brokerCode)).getState();
	}

	public void resetCircuitBreaker(String brokerCode) {
		String normalized = normalize(brokerCode);
		CircuitBreaker cb = brokerCircuitBreakers.get(normalized);
		if (cb != null) {
			cb.reset();
			log.info("Manually reset CircuitBreaker for broker={}", normalized);
		}
	}

	// ───────────────────────────────────────────────────────────────
	// Internal Registry Resolution & Dynamic Rate-Limit Sync
	// ───────────────────────────────────────────────────────────────

	private CircuitBreaker getOrCreateCircuitBreaker(String brokerCode) {
		return brokerCircuitBreakers.computeIfAbsent(brokerCode, code -> {
			String name = "broker-cb-" + code.toLowerCase(Locale.ROOT);
			CircuitBreaker cb = circuitBreakerRegistry.circuitBreaker(name, defaultCbConfig);
			cb.getEventPublisher().onStateTransition(event ->
			log.warn("CircuitBreaker state transition for broker={}: {}", code, event.getStateTransition()));
			return cb;
		});
	}

	private RateLimiter getOrCreateRateLimiter(CompiledBrokerConfig config, RateLimitBucket bucket) {
		String brokerCode = config.brokerCode();
		String key = brokerCode + ":" + bucket.name();
		int configuredRps = Math.max(1, config.rateLimits().requestsPerSecondFor(bucket));

		RateLimiter limiter = brokerRateLimiters.computeIfAbsent(key, k -> {
			String name = "broker-rl-" + brokerCode.toLowerCase(Locale.ROOT) + "-" + bucket.name().toLowerCase(Locale.ROOT);
			Duration timeout = (bucket == RateLimitBucket.ORDER) ? orderRateLimitTimeout : readRateLimitTimeout;
			RateLimiterConfig rlConfig = RateLimiterConfig.custom()
					.limitForPeriod(configuredRps)
					.limitRefreshPeriod(Duration.ofSeconds(1))
					.timeoutDuration(timeout)
					.build();
			activeRateLimits.put(k, configuredRps);
			log.info("Initialized RateLimiter {} with {} req/sec (timeout={}ms)", name, configuredRps, timeout.toMillis());
			return rateLimiterRegistry.rateLimiter(name, rlConfig);
		});

		// Live update if DB rate_limits changed on metadata refresh
		Integer previousRps = activeRateLimits.get(key);
		if (previousRps == null || previousRps != configuredRps) {
			limiter.changeLimitForPeriod(configuredRps);
			activeRateLimits.put(key, configuredRps);
			log.info("Updated RateLimiter {} dynamically: {} -> {} req/sec", key, previousRps, configuredRps);
		}

		return limiter;
	}

	private Retry getOrCreateReadRetry(String brokerCode) {
		return brokerReadRetries.computeIfAbsent(brokerCode, code -> {
			String name = "broker-retry-" + code.toLowerCase(Locale.ROOT);
			return retryRegistry.retry(name, defaultReadRetryConfig);
		});
	}

	private <T> T invokeWithCanonicalTranslation(
			Supplier<T> decorated,
			String brokerCode,
			RateLimitBucket bucket,
			String correlationId) {
		try {
			return decorated.get();
		} catch (CallNotPermittedException ex) {
			throw BrokerException.builder(
					ErrorCode.CIRCUIT_BREAKER_OPEN,
					"Circuit breaker is OPEN for broker " + brokerCode + "; failing fast to protect trading flow")
			.brokerCode(brokerCode)
			.correlationId(correlationId)
			.cause(ex)
			.build();
		} catch (RequestNotPermitted ex) {
			ErrorCode code = (bucket == RateLimitBucket.ORDER)
					? ErrorCode.ALGO_RATE_LIMIT_EXCEEDED
							: ErrorCode.RATE_LIMIT_EXCEEDED;
			throw BrokerException.builder(
					code,
					"Client-side " + bucket + " rate limit exceeded for broker " + brokerCode)
			.brokerCode(brokerCode)
			.correlationId(correlationId)
			.cause(ex)
			.build();
		}
	}

	private static boolean shouldTripCircuitBreaker(Throwable throwable) {
		return throwable instanceof BrokerException be && be.tripsCircuitBreaker();
	}

	private static boolean shouldRetryRead(Throwable throwable) {
		return throwable instanceof BrokerException be && be.isRetryableOnRead();
	}

	private static String normalize(String brokerCode) {
		if (brokerCode == null || brokerCode.isBlank()) {
			throw new BrokerException(ErrorCode.BROKER_NOT_FOUND, "Broker code must not be null or blank");
		}
		return brokerCode.trim().toUpperCase(Locale.ROOT);
	}
}