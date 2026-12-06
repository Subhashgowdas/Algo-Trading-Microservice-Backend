package com.algotrade.broker_service.cache.config;

import java.util.concurrent.TimeUnit;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

@Configuration
public class CaffeineCacheConfig {

	private static final long BROKER_CREDENTIAL_TTL_MINUTES = 5; // short: other instances see changes within this time
	private static final int BROKER_CREDENTIAL_MAX_CAPACITY = 100;
	private static final long BROKER_META_DATA_TTL_MINUTES = 300;
	private static final int BROKER_META_DATA_MAX_CAPACITY = 100;

	@Bean
	public Cache<String,BrokerCredentials> brokerCredentialL1Cache() {
		return Caffeine.newBuilder()
				.expireAfterWrite(BROKER_CREDENTIAL_TTL_MINUTES,TimeUnit.MINUTES)
				.maximumSize(BROKER_CREDENTIAL_MAX_CAPACITY)
				.recordStats()
				.build();
	}

	@Bean
	public Cache<String, BrokerMetaDataConfig> brokerMetaDataL1Cache() {
		return Caffeine.newBuilder()
				.expireAfterWrite(BROKER_META_DATA_TTL_MINUTES,TimeUnit.MINUTES)
				.maximumSize(BROKER_META_DATA_MAX_CAPACITY)
				.recordStats()
				.build();
	}

}
