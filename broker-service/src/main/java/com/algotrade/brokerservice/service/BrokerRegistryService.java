package com.algotrade.brokerservice.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.algotrade.brokerservice.broker.BrokerLoginConfig;
import com.algotrade.brokerservice.cache.CacheInvalidationBus;
import com.algotrade.brokerservice.cache.RedisGuard;
import com.algotrade.brokerservice.dto.MetadataVersion;
import com.algotrade.brokerservice.entity.BrokerMetadata;
import com.algotrade.brokerservice.entity.EntityStatus;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.repository.BrokerMetadataRepository;
import com.algotrade.common.cache.CacheService;
import com.github.benmanes.caffeine.cache.Cache;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * What each broker's login reads from its published metadata ({@link BrokerLoginConfig}): memory (L1),
 * then Redis (L2), then the database.
 * <p>
 * Redis keeps each published version under its own key, {@code broker:metadata:<CODE>:v<N>}, and
 * {@code broker:metadata:<CODE>:current} names the live one; so a reader never sees half of a
 * publish. A publish refreshes this instance at once and tells the others over the invalidation bus
 * (topic {@value #TOPIC}). As a safety net, every instance compares its versions with the database
 * once a minute ({@link #checkForChanges()}: one small query), which also catches a broker switched
 * on or off directly in SQL, as long as its version is raised.
 */
@Service
@Slf4j
public class BrokerRegistryService {

	public static final String TOPIC = "metadata";
	private static final String REDIS_KEY_PREFIX = "broker:metadata:";

	private final BrokerMetadataRepository repository;
	private final CacheService redisCacheService;
	private final Cache<String, BrokerLoginConfig> brokerL1Cache;
	private final BrokerCatalogService catalog;
	private final RedisGuard guard;
	private final CacheInvalidationBus bus;
	private final ObjectMapper objectMapper;
	private final long redisTtlSeconds;

	/** Version and status of every broker as last seen in the database. */
	private final Map<String, MetadataVersion> knownVersions = new ConcurrentHashMap<>();
	private final ReentrantLock refreshLock = new ReentrantLock();

	public BrokerRegistryService(BrokerMetadataRepository repository, CacheService redisCacheService,
			Cache<String, BrokerLoginConfig> brokerL1Cache, BrokerCatalogService catalog, RedisGuard guard,
			CacheInvalidationBus bus, ObjectMapper objectMapper,
			@Value("${app.cache.broker-metadata.redis-ttl:7d}") Duration redisTtl) {
		this.repository = repository;
		this.redisCacheService = redisCacheService;
		this.brokerL1Cache = brokerL1Cache;
		this.catalog = catalog;
		this.guard = guard;
		this.bus = bus;
		this.objectMapper = objectMapper;
		this.redisTtlSeconds = redisTtl.toSeconds();
		bus.subscribe(TOPIC, this::onRemoteChange);
	}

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
	public void refreshAllBrokers() {
		refreshLock.lock();
		try {
			List<BrokerMetadata> activeBrokers = repository.findByStatus(EntityStatus.ACTIVE);

			int redisSuccessCount = 0;
			Set<String> activeCodes = new HashSet<>();
			for (BrokerMetadata entity : activeBrokers) {
				BrokerLoginConfig config = mapToConfig(entity);
				String code = config.brokerCode();
				activeCodes.add(code);
				brokerL1Cache.put(code, config);
				if (cacheSet(config)) {
					redisSuccessCount++;
				}
			}
			List.copyOf(brokerL1Cache.asMap().keySet()).stream()
					.filter(code -> !activeCodes.contains(code))
					.forEach(brokerL1Cache::invalidate);
			rememberVersions(repository.findVersions());
			catalog.invalidate();

			log.info("Primed {} active broker configurations into L1 cache ({} synced to Redis L2).",
					activeBrokers.size(), redisSuccessCount);
		} finally {
			refreshLock.unlock();
		}
	}

	public BrokerLoginConfig getBroker(String brokerCode) {
		String normalizedCode = BrokerCatalogService.normalizeBrokerCode(brokerCode);

		// 1. L1 Caffeine cache lookup
		BrokerLoginConfig l1Value = brokerL1Cache.getIfPresent(normalizedCode);
		if (l1Value != null) {
			return l1Value;
		}

		// 2. L2 Redis: the current version's key
		BrokerLoginConfig l2Value = readCurrentFromRedis(normalizedCode);
		if (l2Value != null) {
			brokerL1Cache.put(normalizedCode, l2Value);
			return l2Value;
		}

		// 3. DB fallback (source of truth)
		log.warn("Cache miss (L1 and L2) for broker: {}. Querying database...", normalizedCode);
		BrokerMetadata dbMetadata = repository.findByBrokerCodeAndStatus(normalizedCode, EntityStatus.ACTIVE)
				.orElseThrow(() -> new BrokerException(
						ErrorCode.BROKER_NOT_FOUND,
						"Broker not supported or inactive: " + normalizedCode
				));

		BrokerLoginConfig config = mapToConfig(dbMetadata);
		brokerL1Cache.put(normalizedCode, config);
		cacheSet(config);
		return config;
	}

	/**
	 * Drops a broker from memory and points Redis away from it (its versioned keys expire on their own).
	 */
	public void evictBroker(String brokerCode) {
		if (brokerCode == null || brokerCode.isBlank()) {
			return;
		}

		String normalizedCode = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		brokerL1Cache.invalidate(normalizedCode);
		cacheDelete(currentKey(normalizedCode));
		catalog.invalidate();
		log.info("Evicted broker {} from L1 and L2 caches.", normalizedCode);
	}

	/**
	 * Reloads one broker from the database into both levels (after a publish).
	 */
	public void refreshBroker(String brokerCode) {
		if (brokerCode == null || brokerCode.isBlank()) {
			return;
		}

		String normalizedCode = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		repository.findByBrokerCodeAndStatus(normalizedCode, EntityStatus.ACTIVE)
				.ifPresentOrElse(
						entity -> {
							BrokerLoginConfig config = mapToConfig(entity);
							brokerL1Cache.put(normalizedCode, config);
							cacheSet(config);
							knownVersions.put(normalizedCode,
									new MetadataVersion(normalizedCode, entity.getVersion(), entity.getStatus()));
							log.info("Refreshed broker {} (v{}) across L1 and L2 caches.", normalizedCode,
									entity.getVersion());
						},
						() -> evictBroker(normalizedCode)
				);
		catalog.invalidate();
	}

	/** A new version was published: reload it here and tell the other instances. */
	public void published(String brokerCode) {
		refreshBroker(brokerCode);
		bus.publish(TOPIC, BrokerCatalogService.normalizeBrokerCode(brokerCode));
	}

	/** Another instance published: reload from the database (not from the message). */
	private void onRemoteChange(String brokerCode) {
		brokerL1Cache.invalidate(brokerCode);
		catalog.invalidate();
		try {
			refreshBroker(brokerCode);
		} catch (RuntimeException ex) {
			log.warn("Reload of broker {} after a publish elsewhere failed; next lookup reads it again", brokerCode, ex);
		}
	}

	/** Safety net for a missed message: compares every broker's version with the database. */
	@Scheduled(fixedDelayString = "${app.cache.broker-metadata.version-check:60s}",
			initialDelayString = "${app.cache.broker-metadata.version-check:60s}")
	public void checkForChanges() {
		List<MetadataVersion> current;
		try {
			current = repository.findVersions();
		} catch (RuntimeException ex) {
			log.debug("Metadata version check skipped: {}", ex.toString());
			return;
		}
		Set<String> seen = new HashSet<>();
		for (MetadataVersion version : current) {
			seen.add(version.brokerCode());
			if (!version.equals(knownVersions.get(version.brokerCode()))) {
				log.info("Broker {} changed (v{} {}): reloading", version.brokerCode(), version.version(),
						version.status());
				refreshBroker(version.brokerCode());
				knownVersions.put(version.brokerCode(), version);
			}
		}
		for (String code : Set.copyOf(knownVersions.keySet())) {
			if (!seen.contains(code)) {
				knownVersions.remove(code);
				evictBroker(code);
			}
		}
	}

	// ---------------------------------------------------------------
	// Private Helpers
	// ---------------------------------------------------------------

	private void rememberVersions(List<MetadataVersion> versions) {
		Map<String, MetadataVersion> byCode = new HashMap<>();
		versions.forEach(v -> byCode.put(v.brokerCode(), v));
		knownVersions.keySet().retainAll(byCode.keySet());
		knownVersions.putAll(byCode);
	}

	private BrokerLoginConfig mapToConfig(BrokerMetadata entity) {
		return new BrokerLoginConfig(entity.getBrokerCode(), entity.getBaseUrl(), entity.getAuthUrl(),
				entity.getVersion());
	}

	private BrokerLoginConfig readCurrentFromRedis(String code) {
		Optional<Object> pointer = guard.get("GET metadata pointer",
				() -> redisCacheService.get(currentKey(code)).orElse(null));
		if (pointer.isEmpty()) {
			return null;
		}
		long version;
		try {
			version = Long.parseLong(String.valueOf(pointer.get()));
		} catch (NumberFormatException ex) {
			cacheDelete(currentKey(code));
			return null;
		}
		String key = versionKey(code, version);
		Optional<Object> raw = guard.get("GET metadata", () -> redisCacheService.get(key).orElse(null));
		if (raw.isEmpty()) {
			return null;
		}
		BrokerLoginConfig config = deserializeFromRedis(raw.get(), key);
		if (config == null) {
			cacheDelete(key); // self-heal a corrupted entry
		}
		return config;
	}

	/**
	 * Stores the config in Redis as a JSON string, the versioned value before the pointer moves to it.
	 */
	private boolean cacheSet(BrokerLoginConfig config) {
		String code = config.brokerCode();
		String jsonPayload = objectMapper.writeValueAsString(config);
		return guard.run("SET metadata", () -> {
			redisCacheService.set(versionKey(code, config.version()), jsonPayload, redisTtlSeconds, TimeUnit.SECONDS);
			redisCacheService.set(currentKey(code), Long.toString(config.version()), redisTtlSeconds, TimeUnit.SECONDS);
		});
	}

	private void cacheDelete(String key) {
		guard.run("DEL metadata", () -> redisCacheService.delete(key));
	}

	static String versionKey(String code, long version) {
		return REDIS_KEY_PREFIX + code + ":v" + version;
	}

	static String currentKey(String code) {
		return REDIS_KEY_PREFIX + code + ":current";
	}

	private BrokerLoginConfig deserializeFromRedis(Object raw, String redisKey) {
		try {
			if (raw instanceof String json) {
				return objectMapper.readValue(json, BrokerLoginConfig.class);
			}
			if (raw instanceof BrokerLoginConfig metadata) {
				return metadata;
			}
			return objectMapper.convertValue(raw, BrokerLoginConfig.class);
		} catch (Exception ex) {
			log.error("Failed to deserialize Redis value for key {} to BrokerLoginConfig.", redisKey, ex);
			return null;
		}
	}
}
