package com.algotrade.broker_service.serviceImpl;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.entiry.BrokerMetadata;
import com.algotrade.broker_service.entiry.EntityStatus;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.repository.BrokerMetadataRepository;
import com.algotrade.broker_service.service.BrokerRegistryService;
import com.algotrade.common.cache.CacheService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class BrokerRegistryServiceImpl implements  BrokerRegistryService{

	private static final String REDIS_KEY_PREFIX = "broker:metadata:";
	private static final long REDIS_TTL_DAYS = 7;

	private final BrokerMetadataRepository repository;
	private final CacheService redisCacheService;
	private final Cache<String, BrokerMetaDataConfig> brokerL1Cache;
	private final ObjectMapper objectMapper;


	@Override
	@EventListener(ApplicationReadyEvent.class)
	public void onStartup() {
		log.info("Executing startup warm-up for Broker Registry caches...");
		try {
			refreshAllBrokers();
		} catch (Exception ex) {
			log.warn("Startup cache warm-up failed. Application will fall back to on-demand lookups. Cause: {}",
					ex.getMessage());
		}
	}

	/**
	 * Reads all active brokers from DB and primes both Caffeine L1 and Redis L2.
	 */
	@Override
	public synchronized void refreshAllBrokers() {
		List<BrokerMetadata> activeBrokers = repository.findByStatus(EntityStatus.ACTV);

		for (BrokerMetadata entity : activeBrokers) {
			BrokerMetaDataConfig config = mapToConfig(entity);
			String code = config.brokerCode().toUpperCase();
			brokerL1Cache.put(code, config);
			cacheSet(buildRedisKey(code), config, REDIS_TTL_DAYS, TimeUnit.DAYS);
		}

		log.info("Primed {} active broker configurations into L1/L2 caches.", activeBrokers.size());
	}

	@Override
	public BrokerMetaDataConfig getBroker(String brokerCode) {

		if (brokerCode == null || brokerCode.isBlank()) {
			throw new BrokerException(ErrorCode.BROKER_NOT_FOUND, "Broker code must not be null or blank");
		}

		String normalizedCode = brokerCode.trim().toUpperCase();

		BrokerMetaDataConfig l1Value = brokerL1Cache.getIfPresent(normalizedCode);
		if (l1Value != null) {
			return l1Value;
		}

		String redisKey = buildRedisKey(normalizedCode);
		Optional<Object> rawRedisValue = cacheGet(redisKey);

		if (rawRedisValue.isPresent()) {
			BrokerMetaDataConfig l2Value = convertToBrokerMetadata(rawRedisValue.get());
			if (l2Value != null) {
				brokerL1Cache.put(normalizedCode, l2Value);
				return l2Value;
			}
		}

		log.warn("Cache miss (L1 and L2) for broker: {}. Querying database...", normalizedCode);
		BrokerMetadata dbMetadata = repository.findByBrokerCodeAndStatus(normalizedCode, EntityStatus.ACTV)
				.orElseThrow(() -> new BrokerException(
						ErrorCode.BROKER_NOT_FOUND,
						"Broker not supported or inactive: " + normalizedCode
						));

		BrokerMetaDataConfig config = mapToConfig(dbMetadata);

		brokerL1Cache.put(normalizedCode, config);
		cacheSet(redisKey, dbMetadata, REDIS_TTL_DAYS, TimeUnit.DAYS);
		return config;
	}

	/**
	 * Evicts a broker from both local memory (L1) and shared Redis (L2).
	 */

	@Override
	public void evictBroker(String brokerCode) {
		if (brokerCode == null || brokerCode.isBlank()) return;

		String normalizedCode = brokerCode.trim().toUpperCase();
		brokerL1Cache.invalidate(normalizedCode);
		cacheDelete(buildRedisKey(normalizedCode));
		log.info("Evicted broker {} from L1 and L2 caches.", normalizedCode);
	}

	/**
	 * Refreshes a single broker across all tiers after an administrative update.
	 */

	@Override
	public void refreshBroker(String brokerCode) {

		if (brokerCode == null || brokerCode.isBlank()) return;
		String normalizedCode = brokerCode.trim().toUpperCase();

		repository.findByBrokerCodeAndStatus(normalizedCode, EntityStatus.ACTV)
		.ifPresentOrElse(
				entity -> {
					BrokerMetaDataConfig config = mapToConfig(entity);
					brokerL1Cache.put(normalizedCode, config);
					cacheSet(buildRedisKey(normalizedCode), config, REDIS_TTL_DAYS, TimeUnit.DAYS);
					log.info("Refreshed broker {} across L1 and L2 caches.", normalizedCode);
				},
				() -> evictBroker(normalizedCode)
				);
	}

	private BrokerMetaDataConfig mapToConfig(BrokerMetadata entity) {
		return new BrokerMetaDataConfig(
				entity.getBrokerCode(),
				entity.getBaseUrl(),
				entity.getAuthUrl(),
				entity.getEndpoints(),
				entity.getCapabilities(),
				entity.getDictionary(),
				entity.getFieldRules(),
				entity.getRateLimits()
				);
	}

	private Optional<Object> cacheGet(String key) {
		try {
			return redisCacheService.get(key);
		} catch (Exception ex) {
			log.warn("Redis GET failed for key {}. Degraded to database fallback. Error: {}", key, ex.getMessage());
			return Optional.empty();
		}
	}

	private void cacheSet(String key, Object value, long ttl, TimeUnit unit) {
		try {
			redisCacheService.set(key, value, ttl, unit);
		} catch (Exception ex) {
			log.warn("Redis SET failed for key {}. Value remains in L1 and DB. Error: {}", key, ex.getMessage());
		}
	}

	private void cacheDelete(String key) {
		try {
			redisCacheService.delete(key);
		} catch (Exception ex) {
			log.warn("Redis DELETE failed for key {}. Error: {}", key, ex.getMessage());
		}
	}

	private String buildRedisKey(String normalizedBrokerCode) {
		return REDIS_KEY_PREFIX + normalizedBrokerCode;
	}

	private BrokerMetaDataConfig convertToBrokerMetadata(Object raw) {
		if (raw instanceof BrokerMetaDataConfig metadata) {
			return metadata;
		}
		try {
			return objectMapper.convertValue(raw, BrokerMetaDataConfig.class);
		} catch (IllegalArgumentException ex) {
			log.error("Failed to deserialize Redis value to BrokerMetadata: {}", ex.getMessage());
			return null;
		}
	}
}