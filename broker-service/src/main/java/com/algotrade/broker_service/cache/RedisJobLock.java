package com.algotrade.broker_service.cache;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * "Run this scheduled job on one instance only": a Redis key {@code job:lock:<name>} held for at most
 * {@code maxHold}. Used instead of ShedLock, which does not support Spring Boot 4 yet.
 * <p>
 * Jobs guarded by this lock must be safe to run twice (they are: every change they make is
 * conditional). So when Redis is down the job runs anyway, on every instance, rather than not at all.
 */
@Component
public class RedisJobLock {

	private static final Logger log = LoggerFactory.getLogger(RedisJobLock.class);

	/** Deletes the lock only if this run still holds it. */
	static final RedisScript<Long> RELEASE = RedisScript.of("""
			if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
			return 0
			""", Long.class);

	private final StringRedisTemplate redis;
	private final RedisGuard guard;

	public RedisJobLock(StringRedisTemplate redis, RedisGuard guard) {
		this.redis = redis;
		this.guard = guard;
	}

	/** Runs {@code job} unless another instance holds the lock. */
	public void runExclusively(String name, Duration maxHold, Runnable job) {
		String key = "job:lock:" + name;
		String token = UUID.randomUUID().toString();
		var acquired = guard.get("SET NX " + key, () -> redis.opsForValue().setIfAbsent(key, token, maxHold));
		if (acquired.isPresent() && !acquired.get()) {
			log.debug("Job {} is running on another instance", name);
			return;
		}
		if (acquired.isEmpty()) {
			log.warn("Job {}: Redis unavailable for the lock, running without it", name);
		}
		try {
			job.run();
		} finally {
			if (acquired.isPresent()) {
				guard.run("release " + key, () -> redis.execute(RELEASE, List.of(key), token));
			}
		}
	}
}
