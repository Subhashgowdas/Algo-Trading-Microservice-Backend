package com.algotrade.broker_service.cache;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.algotrade.broker_service.session.SessionState;
import com.github.benmanes.caffeine.cache.Cache;

import tools.jackson.databind.ObjectMapper;

/**
 * Broker accounts in two cache levels in front of PostgreSQL:
 * <ul>
 * <li>L1, in this instance's memory (Caffeine): the decrypted form, for the trading hot path. Each
 * entry lives until its session ends (minus {@link SessionState#CLOCK_SKEW}), at most
 * {@code max-lifetime}; a "no account" entry lives {@code negative-ttl}.</li>
 * <li>L2, in Redis, shared by all instances: the row still encrypted, under
 * {@code broker:account:<userId>:<BROKER>}, expiring exactly when the session ends.</li>
 * </ul>
 * Reads go L1, then L2, then the database (done by the caller, who passes the result to
 * {@link #loaded}). Changes go to the database first; once committed, {@link #changed} writes them
 * through to both levels and tells the other instances to drop their L1 copy.
 * <p>
 * A write to L2 only lands if it is newer than what is there ({@link AccountSnapshot#isNewerThan},
 * checked inside Redis by {@link #WRITE_IF_NEWER}). A failed L2 write is retried every few seconds
 * ({@link #retryFailedWrites}) so Redis cannot keep an outdated copy after an outage.
 */
public class BrokerAccountCache {

	private static final Logger log = LoggerFactory.getLogger(BrokerAccountCache.class);

	static final String TOPIC = "account";
	static final String KEY_PREFIX = "broker:account:";

	/**
	 * KEYS[1] key; ARGV[1] JSON; ARGV[2] row id; ARGV[3] rank (version, or "inf" for absent); ARGV[4]
	 * expiry, epoch millis. SET + PEXPIREAT rather than SET PXAT, which needs Redis 6.2.
	 */
	static final RedisScript<Long> WRITE_IF_NEWER = RedisScript.of("""
			local cur = redis.call('GET', KEYS[1])
			if cur then
			  local ok, d = pcall(cjson.decode, cur)
			  if ok and type(d) == 'table' and tonumber(d.id) then
			    local curId = tonumber(d.id)
			    local curRank = (d.absent == true) and math.huge or (tonumber(d.version) or -1)
			    local id = tonumber(ARGV[2])
			    local rank = ARGV[3] == 'inf' and math.huge or tonumber(ARGV[3])
			    if curId > id or (curId == id and curRank >= rank) then return 0 end
			  end
			end
			redis.call('SET', KEYS[1], ARGV[1])
			redis.call('PEXPIREAT', KEYS[1], ARGV[4])
			return 1
			""", Long.class);

	private final Cache<String, CachedAccount> l1;
	private final StringRedisTemplate redis;
	private final RedisGuard guard;
	private final CacheInvalidationBus bus;
	private final ObjectMapper json;
	private final Clock clock;
	private final Duration redisTtlWithoutSession;
	private final Duration negativeTtl;
	private final Map<String, AccountSnapshot> failedWrites = new ConcurrentHashMap<>();

	/**
	 * @param redis null to run on L1 only (tests)
	 */
	public BrokerAccountCache(Cache<String, CachedAccount> l1, StringRedisTemplate redis, RedisGuard guard,
			CacheInvalidationBus bus, ObjectMapper json, Clock clock, Duration redisTtlWithoutSession,
			Duration negativeTtl) {
		this.l1 = l1;
		this.redis = redis;
		this.guard = guard;
		this.bus = bus;
		this.json = json;
		this.clock = clock;
		this.redisTtlWithoutSession = redisTtlWithoutSession;
		this.negativeTtl = negativeTtl;
		bus.subscribe(TOPIC, l1::invalidate);
	}

	/** L1 only, no Redis: for tests. */
	public static BrokerAccountCache localOnly(Cache<String, CachedAccount> l1, ObjectMapper json, Clock clock) {
		return new BrokerAccountCache(l1, null, null, CacheInvalidationBus.localOnly(), json, clock,
				Duration.ofHours(24), Duration.ofMinutes(1));
	}

	public static String key(long userId, String brokerCode) {
		return userId + ":" + brokerCode;
	}

	// ------------------------------------------------------------------ reads

	/**
	 * The cached account, from L1 or else L2; null on a miss (then read the database and call
	 * {@link #loaded}).
	 *
	 * @param decode decrypts an L2 copy into its L1 form
	 */
	public CachedAccount get(long userId, String brokerCode, Function<AccountSnapshot, CachedAccount> decode) {
		String key = key(userId, brokerCode);
		CachedAccount cached = l1.getIfPresent(key);
		if (cached != null || redis == null) {
			return cached;
		}
		return guard.get("GET account", () -> redis.opsForValue().get(KEY_PREFIX + key))
				.map(raw -> fromL2(key, raw, decode))
				.orElse(null);
	}

	/**
	 * The cached accounts of one user at the given brokers: L1 first, then one Redis MGET for the
	 * rest. Brokers missing from the result were in neither level.
	 */
	public Map<String, CachedAccount> getAll(long userId, Collection<String> brokerCodes,
			Function<AccountSnapshot, CachedAccount> decode) {
		Map<String, CachedAccount> found = new LinkedHashMap<>();
		List<String> missing = new ArrayList<>();
		for (String code : brokerCodes) {
			CachedAccount cached = l1.getIfPresent(key(userId, code));
			if (cached != null) {
				found.put(code, cached);
			} else {
				missing.add(code);
			}
		}
		if (missing.isEmpty() || redis == null) {
			return found;
		}
		List<String> redisKeys = missing.stream().map(code -> KEY_PREFIX + key(userId, code)).toList();
		guard.get("MGET accounts", () -> redis.opsForValue().multiGet(redisKeys)).ifPresent(values -> {
			for (int i = 0; i < missing.size() && i < values.size(); i++) {
				String raw = values.get(i);
				if (raw != null) {
					CachedAccount account = fromL2(key(userId, missing.get(i)), raw, decode);
					if (account != null) {
						found.put(missing.get(i), account);
					}
				}
			}
		});
		return found;
	}

	private CachedAccount fromL2(String key, String raw, Function<AccountSnapshot, CachedAccount> decode) {
		try {
			CachedAccount account = decode.apply(json.readValue(raw, AccountSnapshot.class));
			putIfNewer(key, account);
			return account;
		} catch (RuntimeException ex) {
			// Unreadable (older format, rotated key): treat as a miss; the database copy replaces it.
			log.debug("Ignoring unreadable L2 entry {}: {}", key, ex.toString());
			return null;
		}
	}

	// ------------------------------------------------------------------ writes

	/** After a database read: cache what was read, unless a newer copy is already cached. */
	public void loaded(CachedAccount account) {
		String key = key(account.snapshot().userId(), account.snapshot().brokerCode());
		putIfNewer(key, account);
		writeL2(key, account.snapshot());
	}

	/**
	 * After a change: once the transaction commits (or now, outside one), caches the new state in L1
	 * and L2 and tells the other instances. On rollback the L1 entry is dropped instead.
	 */
	public void changed(CachedAccount account) {
		String key = key(account.snapshot().userId(), account.snapshot().brokerCode());
		l1.invalidate(key);
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			publishChange(key, account);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCompletion(int status) {
				if (status == STATUS_COMMITTED) {
					publishChange(key, account);
				} else {
					l1.invalidate(key);
				}
			}
		});
	}

	private void publishChange(String key, CachedAccount account) {
		l1.put(key, account); // the writer's copy is the newest by definition
		writeL2(key, account.snapshot());
		bus.publish(TOPIC, key);
	}

	/** Retries L2 writes that failed while Redis was down; called on a schedule. */
	public void retryFailedWrites() {
		if (failedWrites.isEmpty() || !guard.isAvailable()) {
			return;
		}
		for (String key : List.copyOf(failedWrites.keySet())) {
			AccountSnapshot snapshot = failedWrites.remove(key);
			if (snapshot != null) {
				writeL2(key, snapshot);
				bus.publish(TOPIC, key);
			}
		}
	}

	int failedWriteCount() {
		return failedWrites.size();
	}

	private void putIfNewer(String key, CachedAccount account) {
		l1.asMap().merge(key, account,
				(current, candidate) -> candidate.snapshot().isNewerThan(current.snapshot()) ? candidate : current);
	}

	private void writeL2(String key, AccountSnapshot snapshot) {
		if (redis == null) {
			return;
		}
		Instant expireAt = redisExpiry(snapshot, clock.instant());
		String payload = json.writeValueAsString(snapshot);
		boolean written = guard.run("WRITE account", () -> redis.execute(WRITE_IF_NEWER, List.of(KEY_PREFIX + key),
				payload, Long.toString(snapshot.id()), snapshot.absent() ? "inf" : Long.toString(snapshot.version()),
				Long.toString(expireAt.toEpochMilli())));
		if (written) {
			failedWrites.remove(key, snapshot);
		} else {
			failedWrites.merge(key, snapshot, (current, candidate) -> candidate.isNewerThan(current) ? candidate : current);
		}
	}

	/** Until the session ends; a deleted row's marker a day; "never had one" only briefly. */
	Instant redisExpiry(AccountSnapshot snapshot, Instant now) {
		if (snapshot.absent()) {
			return now.plus(snapshot.id() > 0 ? redisTtlWithoutSession : negativeTtl);
		}
		Instant sessionEnd = snapshot.accessTokenExpiresAt();
		if (sessionEnd != null && sessionEnd.minus(SessionState.CLOCK_SKEW).isAfter(now)) {
			return sessionEnd.minus(SessionState.CLOCK_SKEW);
		}
		return now.plus(redisTtlWithoutSession);
	}
}
