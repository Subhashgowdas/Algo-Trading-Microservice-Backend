package com.algotrade.authservice.service.ratelimit;

import java.time.Duration;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis fixed-window rate limiter. Increment and expiry run in one Lua script, so they are
 * atomic: a counter always has a TTL. A key found without a TTL (for example one left by
 * the previous non-atomic limiter) is given one, so it can't block forever.
 */
@Component
public class RedisRateLimiter implements RateLimiter {

	static final String KEY_PREFIX = "auth:rl:";

	@SuppressWarnings("rawtypes")
	private static final RedisScript<List> INCREMENT_SCRIPT = new DefaultRedisScript<>("""
			local count = redis.call('INCR', KEYS[1])
			local ttl = redis.call('PTTL', KEYS[1])
			if ttl < 0 then
			  redis.call('PEXPIRE', KEYS[1], ARGV[1])
			  ttl = tonumber(ARGV[1])
			end
			return {count, ttl}
			""", List.class);

	private final StringRedisTemplate redis;

	public RedisRateLimiter(StringRedisTemplate redis) {
		this.redis = redis;
	}

	@Override
	public Decision tryAcquire(String key, int limit, Duration window) {
		List<?> result = redis.execute(INCREMENT_SCRIPT, List.of(KEY_PREFIX + key), String.valueOf(window.toMillis()));
		long count = ((Number) result.get(0)).longValue();
		long ttlMillis = ((Number) result.get(1)).longValue();
		return new Decision(count <= limit, count, Duration.ofMillis(Math.max(ttlMillis, 0)));
	}

	@Override
	public Usage peek(String key) {
		String value = redis.opsForValue().get(KEY_PREFIX + key);
		if (value == null) {
			return Usage.NONE;
		}
		Long ttlMillis = redis.getExpire(KEY_PREFIX + key, java.util.concurrent.TimeUnit.MILLISECONDS);
		return new Usage(Long.parseLong(value), Duration.ofMillis(ttlMillis == null ? 0 : Math.max(ttlMillis, 0)));
	}

	@Override
	public void reset(String key) {
		redis.delete(KEY_PREFIX + key);
	}
}
