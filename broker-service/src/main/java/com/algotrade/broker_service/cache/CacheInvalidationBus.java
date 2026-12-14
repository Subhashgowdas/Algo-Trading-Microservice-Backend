package com.algotrade.broker_service.cache;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Tells the other broker-service instances to drop an in-memory (L1) entry after a change, so they
 * do not serve it until it expires. Messages go over Redis pub/sub channel {@link #CHANNEL} as
 * {@code <sender id> <topic>:<key>}; an instance ignores its own.
 * <p>
 * Pub/sub delivers at most once: a message lost while Redis is down is not replayed. That is why
 * every L1 entry also has a short maximum lifetime.
 */
public class CacheInvalidationBus implements MessageListener {

	private static final Logger log = LoggerFactory.getLogger(CacheInvalidationBus.class);

	public static final String CHANNEL = "algotrade:cache:invalidate";

	private final StringRedisTemplate redis;
	private final RedisGuard guard;
	private final String instanceId = UUID.randomUUID().toString();
	private final Map<String, Consumer<String>> handlers = new ConcurrentHashMap<>();

	public CacheInvalidationBus(StringRedisTemplate redis, RedisGuard guard) {
		this.redis = redis;
		this.guard = guard;
	}

	/** A bus that only runs local handlers: for tests and for running without Redis. */
	public static CacheInvalidationBus localOnly() {
		return new CacheInvalidationBus(null, null);
	}

	/** @param topic e.g. {@code account}; the handler gets the key after {@code topic:} */
	public void subscribe(String topic, Consumer<String> handler) {
		if (handlers.putIfAbsent(topic, handler) != null) {
			throw new IllegalStateException("Topic already has a handler: " + topic);
		}
	}

	public void publish(String topic, String key) {
		if (redis == null) {
			return;
		}
		String message = instanceId + " " + topic + ":" + key;
		if (!guard.run("PUBLISH " + CHANNEL, () -> redis.convertAndSend(CHANNEL, message))) {
			log.debug("Invalidation not sent (Redis unavailable): {}:{}", topic, key);
		}
	}

	@Override
	public void onMessage(Message message, byte[] pattern) {
		String body = new String(message.getBody(), StandardCharsets.UTF_8);
		int space = body.indexOf(' ');
		int colon = body.indexOf(':', space + 1);
		if (space <= 0 || colon < 0) {
			log.debug("Ignoring malformed invalidation message");
			return;
		}
		if (body.substring(0, space).equals(instanceId)) {
			return;
		}
		Consumer<String> handler = handlers.get(body.substring(space + 1, colon));
		if (handler != null) {
			try {
				handler.accept(body.substring(colon + 1));
			} catch (RuntimeException ex) {
				log.warn("Invalidation handler failed for {}", body.substring(space + 1), ex);
			}
		}
	}
}
