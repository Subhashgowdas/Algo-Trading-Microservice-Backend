package com.algotrade.brokerservice.cache.config;

import java.time.Clock;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.algotrade.brokerservice.cache.BrokerAccountCache;
import com.algotrade.brokerservice.cache.CacheInvalidationBus;
import com.algotrade.brokerservice.cache.CacheInvalidationListener;
import com.algotrade.brokerservice.cache.CachedAccount;
import com.algotrade.brokerservice.cache.RedisGuard;
import com.github.benmanes.caffeine.cache.Cache;

import tools.jackson.databind.ObjectMapper;

/**
 * Redis (L2) side of the caches: the shared account cache and the invalidation messages between
 * instances. If Redis is down at startup the listener keeps retrying in the background; the service
 * still starts and serves from memory and PostgreSQL.
 */
@Configuration
@EnableScheduling
public class RedisCacheConfig {

	@Bean
	CacheInvalidationBus cacheInvalidationBus(StringRedisTemplate redis, RedisGuard guard) {
		return new CacheInvalidationBus(redis, guard);
	}

	@Bean
	CacheInvalidationListener cacheInvalidationListener(RedisConnectionFactory connectionFactory,
			CacheInvalidationBus bus) {
		return new CacheInvalidationListener(connectionFactory, bus, Duration.ofSeconds(10).toMillis());
	}

	@Bean
	BrokerAccountCache brokerAccountCache(Cache<String, CachedAccount> brokerAccountL1Cache, StringRedisTemplate redis,
			RedisGuard guard, CacheInvalidationBus bus, ObjectMapper objectMapper,
			@Value("${app.cache.accounts.redis-ttl-without-session:24h}") Duration redisTtlWithoutSession,
			@Value("${app.cache.accounts.negative-ttl:1m}") Duration negativeTtl) {
		return new BrokerAccountCache(brokerAccountL1Cache, redis, guard, bus, objectMapper, Clock.systemUTC(),
				redisTtlWithoutSession, negativeTtl);
	}
}
