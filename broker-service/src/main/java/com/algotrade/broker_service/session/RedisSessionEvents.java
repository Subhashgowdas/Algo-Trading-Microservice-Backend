package com.algotrade.broker_service.session;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.algotrade.broker_service.cache.RedisGuard;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.service.CredentialService;

import tools.jackson.databind.ObjectMapper;

/**
 * Session events for the user's screens, published on Redis channel {@link #CHANNEL} as JSON
 * ({@code {"type":"SESSION_EXPIRING","userId":7,"brokerCode":"ZERODHA","expiresAt":"...","minutesLeft":5}}).
 * The web app relays them to the signed-in user's browser (server-sent events).
 * <p>
 * Expiry warnings are kept in a Redis sorted set {@link #DUE_KEY}, scored by when they are due.
 * Every instance polls it; {@link #CLAIM_DUE} takes due entries and removes them in one step, so each
 * warning is sent once however many instances run, and none is lost when an instance restarts.
 * Before sending, a warning is checked against the account: if the user logged in again or out
 * meanwhile, it is dropped. Warnings are only sent while a market is open; the "expired" event always.
 */
@Component
public class RedisSessionEvents implements SessionEvents {

	private static final Logger log = LoggerFactory.getLogger(RedisSessionEvents.class);

	public static final String CHANNEL = "algotrade:session:events";
	static final String DUE_KEY = "broker:session:due";
	/** A warning this late is no use any more (the instance or Redis was down): skipped. */
	static final Duration TOO_LATE = Duration.ofMinutes(2);
	static final int BATCH = 200;

	/** KEYS[1] due set; ARGV[1] now (epoch ms); ARGV[2] batch size. Returns the claimed members. */
	@SuppressWarnings("rawtypes")
	static final RedisScript<List> CLAIM_DUE = RedisScript.of("""
			local items = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, tonumber(ARGV[2]))
			if #items > 0 then redis.call('ZREM', KEYS[1], unpack(items)) end
			return items
			""", List.class);

	public enum Type { SESSION_LIVE, SESSION_EXPIRING, SESSION_EXPIRED, SESSION_ENDED }

	/** One due entry: {@code userId|BROKER|expiresAtMillis|leadSeconds}; lead 0 is the expiry itself. */
	record Due(long userId, String brokerCode, long expiresAtMillis, long leadSeconds) {

		static Optional<Due> parse(String member) {
			String[] parts = member.split("\\|");
			if (parts.length != 4) {
				return Optional.empty();
			}
			try {
				return Optional.of(new Due(Long.parseLong(parts[0]), parts[1], Long.parseLong(parts[2]),
						Long.parseLong(parts[3])));
			} catch (NumberFormatException ex) {
				return Optional.empty();
			}
		}

		String member() {
			return userId + "|" + brokerCode + "|" + expiresAtMillis + "|" + leadSeconds;
		}

		long dueAtMillis() {
			return expiresAtMillis - leadSeconds * 1000;
		}
	}

	private final StringRedisTemplate redis;
	private final RedisGuard guard;
	private final ObjectMapper json;
	private final TradingCalendar calendar;
	private final SessionProperties properties;
	private final ObjectProvider<CredentialService> credentials;
	private final Clock clock = Clock.systemUTC();

	public RedisSessionEvents(StringRedisTemplate redis, RedisGuard guard, ObjectMapper json, TradingCalendar calendar,
			SessionProperties properties, ObjectProvider<CredentialService> credentials) {
		this.redis = redis;
		this.guard = guard;
		this.json = json;
		this.calendar = calendar;
		this.properties = properties;
		this.credentials = credentials;
	}

	@Override
	public void sessionStarted(long userId, String brokerCode, Instant expiresAt) {
		publish(Type.SESSION_LIVE, userId, brokerCode, expiresAt, null);
		long expiresAtMillis = expiresAt.toEpochMilli();
		List<Due> entries = new ArrayList<>();
		properties.warnings().forEach(lead -> entries.add(new Due(userId, brokerCode, expiresAtMillis, lead.toSeconds())));
		entries.add(new Due(userId, brokerCode, expiresAtMillis, 0));
		long now = clock.millis();
		guard.run("ZADD " + DUE_KEY, () -> entries.stream()
				.filter(due -> due.dueAtMillis() > now)
				.forEach(due -> redis.opsForZSet().add(DUE_KEY, due.member(), due.dueAtMillis())));
	}

	@Override
	public void sessionEnded(long userId, String brokerCode) {
		publish(Type.SESSION_ENDED, userId, brokerCode, null, null);
	}

	/** Sends the warnings and expiry events that are due. */
	@Scheduled(fixedDelayString = "${app.session.due-poll:15s}", initialDelayString = "${app.session.due-poll:15s}")
	public void sendDue() {
		long now = clock.millis();
		@SuppressWarnings("unchecked")
		List<Object> claimed = guard.get("claim due warnings",
				() -> (List<Object>) redis.execute(CLAIM_DUE, List.of(DUE_KEY), Long.toString(now), Integer.toString(BATCH)))
				.orElse(List.of());
		for (Object member : claimed) {
			Due.parse(String.valueOf(member)).ifPresent(due -> send(due, now));
		}
	}

	private void send(Due due, long now) {
		if (now - due.dueAtMillis() > TOO_LATE.toMillis()) {
			log.debug("Skipping late session event {}", due.member());
			return;
		}
		if (!stillCurrent(due)) {
			return; // logged in again (new expiry) or out since this was scheduled
		}
		Instant expiresAt = Instant.ofEpochMilli(due.expiresAtMillis());
		if (due.leadSeconds() == 0) {
			publish(Type.SESSION_EXPIRED, due.userId(), due.brokerCode(), expiresAt, 0L);
		} else if (calendar.isAnyMarketOpen(Instant.ofEpochMilli(now))) {
			publish(Type.SESSION_EXPIRING, due.userId(), due.brokerCode(), expiresAt,
					Math.max(1, (due.expiresAtMillis() - now + 59_999) / 60_000));
		}
	}

	private boolean stillCurrent(Due due) {
		try {
			return credentials.getObject().findCredentials(due.userId(), due.brokerCode())
					.map(BrokerCredentials::accessTokenExpiry)
					.filter(expiry -> expiry == due.expiresAtMillis())
					.isPresent();
		} catch (RuntimeException ex) {
			log.warn("Could not check session for user={} broker={}: {}", due.userId(), due.brokerCode(), ex.toString());
			return false;
		}
	}

	private void publish(Type type, long userId, String brokerCode, Instant expiresAt, Long minutesLeft) {
		Map<String, Object> event = new LinkedHashMap<>();
		event.put("type", type.name());
		event.put("userId", userId);
		event.put("brokerCode", brokerCode);
		if (expiresAt != null) {
			event.put("expiresAt", expiresAt.toString());
		}
		if (minutesLeft != null) {
			event.put("minutesLeft", minutesLeft);
		}
		event.put("at", clock.instant().toString());
		String payload = json.writeValueAsString(event);
		if (!guard.run("PUBLISH " + CHANNEL, () -> redis.convertAndSend(CHANNEL, payload))) {
			log.debug("Session event not sent (Redis unavailable): {} user={} broker={}", type, userId, brokerCode);
		}
	}
}
