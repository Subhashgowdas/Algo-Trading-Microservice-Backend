package com.algotrade.broker_service.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

/**
 * The {@code state} value of a broker login (OAuth login-CSRF protection).
 * <p>
 * When the user starts a broker login, a random state is created and stored for that user and
 * broker; the broker sends it back to the redirect page with the request token. The session is only
 * created when the state comes back unchanged, from the same user, for the same broker, within
 * {@link #TTL}, and only once. Without it, an attacker could make a victim's browser complete the
 * attacker's broker login and so trade in the attacker's broker account (or the reverse).
 * <p>
 * Stored in Redis, so it works across instances; only a SHA-256 of the state is used as the key.
 */
@Service
public class BrokerLoginStateService {

	static final Duration TTL = Duration.ofMinutes(10);
	static final String KEY_PREFIX = "broker:login-state:";
	private static final int STATE_BYTES = 24; // 32 characters of base64url
	private static final int MAX_STATE_LENGTH = 128;
	/** GET + DEL in one atomic step; GETDEL itself needs Redis 6.2 (local Windows Redis is 5). */
	static final RedisScript<String> GET_AND_DELETE = RedisScript.of(
			"local v = redis.call('GET', KEYS[1]); if v then redis.call('DEL', KEYS[1]) end; return v", String.class);

	private final StringRedisTemplate redis;
	private final SecureRandom random = new SecureRandom();

	public BrokerLoginStateService(StringRedisTemplate redis) {
		this.redis = redis;
	}

	/** Creates a state for this user's login to this broker. */
	public String issue(long userId, String brokerCode) {
		byte[] bytes = new byte[STATE_BYTES];
		random.nextBytes(bytes);
		String state = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		redis.opsForValue().set(key(state), owner(userId, brokerCode), TTL);
		return state;
	}

	/**
	 * Uses up the state (read and delete in one atomic step, so it works once even with two
	 * requests at the same time).
	 *
	 * @throws BrokerException BROKER_LOGIN_STATE_INVALID when it is missing, unknown, expired, already
	 *         used, or issued to another user or broker
	 */
	public void consume(long userId, String brokerCode, String state) {
		if (state == null || state.isBlank() || state.length() > MAX_STATE_LENGTH) {
			throw invalid(brokerCode);
		}
		String stored = redis.execute(GET_AND_DELETE, List.of(key(state)));
		if (!owner(userId, brokerCode).equals(stored)) {
			throw invalid(brokerCode);
		}
	}

	private static BrokerException invalid(String brokerCode) {
		return BrokerException.builder(ErrorCode.BROKER_LOGIN_STATE_INVALID,
				"This broker login has expired or was not started here. Start the broker login again.")
				.brokerCode(BrokerCatalogService.normalizeBrokerCode(brokerCode)).build();
	}

	private static String owner(long userId, String brokerCode) {
		return userId + ":" + BrokerCatalogService.normalizeBrokerCode(brokerCode);
	}

	private static String key(String state) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(state.getBytes(StandardCharsets.UTF_8));
			return KEY_PREFIX + HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 not available", e);
		}
	}
}
