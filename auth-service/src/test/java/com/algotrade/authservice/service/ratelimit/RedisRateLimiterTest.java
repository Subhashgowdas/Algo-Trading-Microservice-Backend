package com.algotrade.authservice.service.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Runs the Lua script against a real Redis on localhost:6379 (override with REDIS_HOST /
 * REDIS_PORT). Skipped when no Redis is reachable. Keys use a random test prefix and are
 * deleted afterwards.
 */
class RedisRateLimiterTest {

	private static LettuceConnectionFactory connectionFactory;
	private static StringRedisTemplate redis;
	private static RedisRateLimiter limiter;
	private static final String TEST_PREFIX = "test-" + UUID.randomUUID() + ":";

	@BeforeAll
	static void connect() {
		String host = System.getenv().getOrDefault("REDIS_HOST", "localhost");
		int port = Integer.parseInt(System.getenv().getOrDefault("REDIS_PORT", "6379"));
		connectionFactory = new LettuceConnectionFactory(host, port);
		connectionFactory.afterPropertiesSet();
		connectionFactory.start();
		redis = new StringRedisTemplate(connectionFactory);
		boolean reachable;
		try {
			reachable = "PONG".equalsIgnoreCase(connectionFactory.getConnection().ping());
		} catch (RuntimeException ex) {
			reachable = false;
		}
		assumeTrue(reachable, "Redis not reachable on " + host + ":" + port + "; skipping");
		limiter = new RedisRateLimiter(redis);
	}

	@AfterAll
	static void cleanUp() {
		if (redis != null && limiter != null) {
			var keys = redis.keys(RedisRateLimiter.KEY_PREFIX + TEST_PREFIX + "*");
			if (keys != null && !keys.isEmpty()) {
				redis.delete(keys);
			}
		}
		if (connectionFactory != null) {
			connectionFactory.destroy();
		}
	}

	@Test
	void countsWithinWindowAndBlocksAfterLimit() {
		String key = TEST_PREFIX + "limit";
		assertThat(limiter.tryAcquire(key, 2, Duration.ofSeconds(30)).allowed()).isTrue();
		assertThat(limiter.tryAcquire(key, 2, Duration.ofSeconds(30)).allowed()).isTrue();

		RateLimiter.Decision third = limiter.tryAcquire(key, 2, Duration.ofSeconds(30));
		assertThat(third.allowed()).isFalse();
		assertThat(third.count()).isEqualTo(3);
		assertThat(third.retryAfter()).isPositive().isLessThanOrEqualTo(Duration.ofSeconds(30));
	}

	@Test
	void firstIncrementAlwaysSetsAnExpiry() {
		String key = TEST_PREFIX + "ttl";
		limiter.tryAcquire(key, 5, Duration.ofSeconds(60));

		Long ttl = redis.getExpire(RedisRateLimiter.KEY_PREFIX + key, TimeUnit.SECONDS);
		assertThat(ttl).isBetween(1L, 60L);
	}

	@Test
	void keyLeftWithoutExpiryIsHealed() {
		String key = TEST_PREFIX + "stuck";
		redis.opsForValue().set(RedisRateLimiter.KEY_PREFIX + key, "99"); // no TTL, like the old limiter could leave

		limiter.tryAcquire(key, 5, Duration.ofSeconds(60));

		assertThat(redis.getExpire(RedisRateLimiter.KEY_PREFIX + key, TimeUnit.SECONDS)).isBetween(1L, 60L);
	}

	@Test
	void peekDoesNotCountAndResetClears() {
		String key = TEST_PREFIX + "peek";
		limiter.tryAcquire(key, 5, Duration.ofSeconds(60));

		assertThat(limiter.peek(key).count()).isEqualTo(1);
		assertThat(limiter.peek(key).count()).isEqualTo(1);

		limiter.reset(key);
		assertThat(limiter.peek(key)).isEqualTo(RateLimiter.Usage.NONE);
	}
}
