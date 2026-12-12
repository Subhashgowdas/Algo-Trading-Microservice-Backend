package com.algotrade.broker_service.cache.config;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/** In-memory (L1) caches. Sizes and lifetimes come from {@code app.cache.*} in application.yaml. */
@Configuration
public class CaffeineCacheConfig {

	/** Decrypted credentials. Short: with several instances, another one sees a change within this time. */
	@Bean
	public Cache<String, BrokerCredentials> brokerCredentialL1Cache(
			@Value("${app.cache.credentials.ttl:5m}") Duration ttl,
			@Value("${app.cache.credentials.max-size:100}") long maxSize) {
		return Caffeine.newBuilder()
				.expireAfterWrite(ttl)
				.maximumSize(maxSize)
				.recordStats()
				.build();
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
