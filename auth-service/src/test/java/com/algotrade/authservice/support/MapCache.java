package com.algotrade.authservice.support;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import com.algotrade.common.cache.CacheService;

/** CacheService backed by a map; TTLs are ignored (expiry is tested through the stored times). */
public final class MapCache implements CacheService {

	private final Map<String, Object> values = new HashMap<>();

	@Override
	public void set(String key, Object value, long ttl, TimeUnit unit) {
		values.put(key, value);
	}

	@Override
	public Optional<Object> get(String key) {
		return Optional.ofNullable(values.get(key));
	}

	@Override
	public void delete(String key) {
		values.remove(key);
	}

	@Override
	public boolean exists(String key) {
		return values.containsKey(key);
	}

	public Set<String> keys() {
		return values.keySet();
	}
}
