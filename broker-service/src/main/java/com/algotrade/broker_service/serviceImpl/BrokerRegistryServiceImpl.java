package com.algotrade.broker_service.serviceImpl;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import com.algotrade.broker_service.dto.BrokerMetaDataConfig;
import com.algotrade.broker_service.entity.BrokerMetadata;
import com.algotrade.broker_service.entity.EntityStatus;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.repository.BrokerMetadataRepository;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.algotrade.broker_service.service.BrokerRegistryService;
import com.algotrade.common.cache.CacheService;
import com.github.benmanes.caffeine.cache.Cache;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

@Service
@Slf4j
public class BrokerRegistryServiceImpl implements BrokerRegistryService {

	private static final String REDIS_KEY_PREFIX = "broker:metadata:";

	private final BrokerMetadataRepository repository;
	private final CacheService redisCacheService;
	private final Cache<String, BrokerMetaDataConfig> brokerL1Cache;
	private final ObjectMapper objectMapper;
	private final long redisTtlSeconds;

	private final ReentrantLock refreshLock = new ReentrantLock();

	public BrokerRegistryServiceImpl(BrokerMetadataRepository repository, CacheService redisCacheService,
			Cache<String, BrokerMetaDataConfig> brokerL1Cache, ObjectMapper objectMapper,
			@Value("${app.cache.broker-metadata.redis-ttl:7d}") Duration redisTtl) {
		this.repository = repository;
		this.redisCacheService = redisCacheService;
		this.brokerL1Cache = brokerL1Cache;
		this.objectMapper = objectMapper;
		this.redisTtlSeconds = redisTtl.toSeconds();
	}

	@Override
	@EventListener(ApplicationReadyEvent.class)
	public void onStartup() {
		log.info("Executing startup warm-up for Broker Registry caches...");
		try {
			refreshAllBrokers();
		} catch (Exception ex) {
			log.error("Startup cache warm-up failed. Application will fall back to on-demand lookups.", ex);
		}
	}

	/**
	 * Reads all active brokers from DB and primes both Caffeine L1 and Redis L2. Brokers cached
	 * earlier that are no longer active are evicted, so they stop being served.
	 */
	@Override
	public void refreshAllBrokers() {
		refreshLock.lock();
		try {
			List<BrokerMetadata> activeBrokers = repository.findByStatus(EntityStatus.ACTIVE);

			int redisSuccessCount = 0;
			Set<String> activeCodes = new HashSet<>();
			for (BrokerMetadata entity : activeBrokers) {
				BrokerMetaDataConfig config = mapToConfig(entity);
				String code = config.brokerCode();
				activeCodes.add(code);
				brokerL1Cache.put(code, config);
				if (cacheSet(buildRedisKey(code), config)) {
					redisSuccessCount++;
				}
			}
			List.copyOf(brokerL1Cache.asMap().keySet()).stream()
					.filter(code -> !activeCodes.contains(code))
					.forEach(this::evictBroker);

			log.info("Primed {} active broker configurations into L1 cache ({} synced to Redis L2).",
					activeBrokers.size(), redisSuccessCount);
		} finally {
			refreshLock.unlock();
		}
	}

	@Override
	public BrokerMetaDataConfig getBroker(String brokerCode) {
		String normalizedCode = BrokerCatalogService.normalizeBrokerCode(brokerCode);

		// 1. L1 Caffeine cache lookup
		BrokerMetaDataConfig l1Value = brokerL1Cache.getIfPresent(normalizedCode);
		if (l1Value != null) {
			return l1Value;
		}

		// 2. L2 Redis cache lookup
		String redisKey = buildRedisKey(normalizedCode);
		Optional<Object> rawRedisValue = cacheGet(redisKey);
		if (rawRedisValue.isPresent()) {
			BrokerMetaDataConfig l2Value = deserializeFromRedis(rawRedisValue.get(), redisKey);
			if (l2Value != null) {
				brokerL1Cache.put(normalizedCode, l2Value);
				return l2Value;
			}
			// Self-heal corrupted or stale Redis entry
			cacheDelete(redisKey);
		}

		// 3. DB fallback (source of truth)
		log.warn("Cache miss (L1 and L2) for broker: {}. Querying database...", normalizedCode);
		BrokerMetadata dbMetadata = repository.findByBrokerCodeAndStatus(normalizedCode, EntityStatus.ACTIVE)
				.orElseThrow(() -> new BrokerException(
						ErrorCode.BROKER_NOT_FOUND,
						"Broker not supported or inactive: " + normalizedCode
				));

		BrokerMetaDataConfig config = mapToConfig(dbMetadata);
		brokerL1Cache.put(normalizedCode, config);
		cacheSet(redisKey, config);
		return config;
	}

	/**
	 * Evicts a broker from both local memory (L1) and shared Redis (L2).
	 */
	@Override
	public void evictBroker(String brokerCode) {
		if (brokerCode == null || brokerCode.isBlank()) {
			return;
		}

		String normalizedCode = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		brokerL1Cache.invalidate(normalizedCode);
		cacheDelete(buildRedisKey(normalizedCode));
		log.info("Evicted broker {} from L1 and L2 caches.", normalizedCode);
	}

	/**
	 * Refreshes a single broker across all tiers after an administrative update.
	 */
	@Override
	public void refreshBroker(String brokerCode) {
		if (brokerCode == null || brokerCode.isBlank()) {
			return;
		}

		String normalizedCode = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		repository.findByBrokerCodeAndStatus(normalizedCode, EntityStatus.ACTIVE)
				.ifPresentOrElse(
						entity -> {
							BrokerMetaDataConfig config = mapToConfig(entity);
							brokerL1Cache.put(normalizedCode, config);
							cacheSet(buildRedisKey(normalizedCode), config);
							log.info("Refreshed broker {} across L1 and L2 caches.", normalizedCode);
						},
						() -> evictBroker(normalizedCode)
				);
	}

	// ---------------------------------------------------------------
	// Private Helpers
	// ---------------------------------------------------------------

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
			log.error("Redis GET failed for key {}. Falling back to database.", key, ex);
			return Optional.empty();
		}
	}

	/**
	 * Serializes BrokerMetaDataConfig to a JSON String before storing in Redis so
	 * Jackson 3 JsonNode fields and Java records never fail Redis value serialization.
	 */
	private boolean cacheSet(String key, BrokerMetaDataConfig config) {
		try {
			String jsonPayload = objectMapper.writeValueAsString(config);
			redisCacheService.set(key, jsonPayload, redisTtlSeconds, TimeUnit.SECONDS);
			return true;
		} catch (Exception ex) {
			log.error("Redis SET failed for key {}. Value remains in L1 and DB.", key, ex);
			return false;
		}
	}

	private void cacheDelete(String key) {
		try {
			redisCacheService.delete(key);
		} catch (Exception ex) {
			log.error("Redis DELETE failed for key {}.", key, ex);
		}
	}

	private String buildRedisKey(String normalizedBrokerCode) {
		return REDIS_KEY_PREFIX + normalizedBrokerCode;
	}

	private BrokerMetaDataConfig deserializeFromRedis(Object raw, String redisKey) {
		try {
			if (raw instanceof String json) {
				return objectMapper.readValue(json, BrokerMetaDataConfig.class);
			}
			if (raw instanceof BrokerMetaDataConfig metadata) {
				return metadata;
			}
			return objectMapper.convertValue(raw, BrokerMetaDataConfig.class);
		} catch (Exception ex) {
			log.error("Failed to deserialize Redis value for key {} to BrokerMetaDataConfig.", redisKey, ex);
			return null;
		}
	}
}
