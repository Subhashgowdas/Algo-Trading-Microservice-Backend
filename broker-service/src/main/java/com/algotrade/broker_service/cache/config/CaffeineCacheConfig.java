package com.algotrade.broker_service.cache.config;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.broker_service.cache.CachedAccount;
import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.session.SessionState;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;

/** In-memory (L1) caches. Sizes and lifetimes come from {@code app.cache.*} in application.yaml. */
@Configuration
public class CaffeineCacheConfig {

	/**
	 * Broker accounts, decrypted (see {@code BrokerAccountCache}). An entry with a live session
	 * expires when the session does; every entry at most after {@code max-lifetime}, which bounds how
	 * long a missed invalidation message can leave a stale copy; "no account" after {@code negative-ttl}.
	 */
	@Bean
	public Cache<String, CachedAccount> brokerAccountL1Cache(
			@Value("${app.cache.accounts.max-lifetime:30m}") Duration maxLifetime,
			@Value("${app.cache.accounts.negative-ttl:1m}") Duration negativeTtl,
			@Value("${app.cache.accounts.max-size:10000}") long maxSize) {
		return Caffeine.newBuilder()
				.expireAfter(accountExpiry(Clock.systemUTC(), maxLifetime, negativeTtl))
				.maximumSize(maxSize)
				.recordStats()
				.build();
	}

	static Expiry<String, CachedAccount> accountExpiry(Clock clock, Duration maxLifetime, Duration negativeTtl) {
		return Expiry.writing((key, account) -> lifetime(account, clock.instant(), maxLifetime, negativeTtl));
	}

	static Duration lifetime(CachedAccount account, Instant now, Duration maxLifetime, Duration negativeTtl) {
		if (account.isAbsent()) {
			return negativeTtl;
		}
		Instant sessionEnd = account.snapshot().accessTokenExpiresAt();
		if (sessionEnd != null) {
			Duration untilEnd = Duration.between(now, sessionEnd.minus(SessionState.CLOCK_SKEW));
			if (untilEnd.isPositive() && untilEnd.compareTo(maxLifetime) < 0) {
				return untilEnd;
			}
		}
		return maxLifetime;
	}

	@Bean
	public Cache<String, BrokerMetaDataConfig> brokerMetaDataL1Cache(
			@Value("${app.cache.broker-metadata.ttl:5h}") Duration ttl,
			@Value("${app.cache.broker-metadata.max-size:100}") long maxSize) {
		return Caffeine.newBuilder()
				.expireAfterWrite(ttl)
				.maximumSize(maxSize)
				.recordStats()
				.build();
	}
}
