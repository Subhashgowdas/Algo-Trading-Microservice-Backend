package com.algotrade.security.brokersession;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.security.internal.InternalClients;

/**
 * One broker's sessions from broker-service's internal API
 * ({@code GET /internal/v1/broker-sessions/{broker}/users/{id}}), kept for {@code cache-for} so a call
 * does not wait on a second service each time. A session the broker refuses is forgotten at once
 * ({@link #forget}). broker-service down is not "not logged in": it throws.
 */
public class BrokerServiceSessions implements BrokerSessions {

	/** A missing session is asked for again soon: the user may be logging in right now. */
	static final Duration CACHE_MISSING = Duration.ofSeconds(5);

	record Wire(String apiKey, String accessToken, Instant expiresAt) {
		@Override
		public String toString() {
			return "Wire[apiKey=" + apiKey + ", accessToken=***]";
		}
	}

	private record Cached(Optional<BrokerSession> session, Instant expiresAt, Instant until) {}

	private final String broker;
	private final RestClient rest;
	private final Duration cacheFor;
	private final Clock clock;
	private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

	/** @throws IllegalStateException without the service key */
	public BrokerServiceSessions(String broker, BrokerServiceProperties properties, Clock clock) {
		this.broker = broker;
		this.rest = InternalClients.create(properties.url(), properties.internalApiKey(), properties.timeout(),
				"Reading " + broker + " sessions from broker-service");
		this.cacheFor = properties.cacheFor();
		this.clock = clock;
	}

	@Override
	public Optional<BrokerSession> find(long userId) {
		Instant now = clock.instant();
		Cached cached = cache.get(userId);
		if (cached != null && now.isBefore(cached.until())
				&& (cached.expiresAt() == null || now.isBefore(cached.expiresAt()))) {
			return cached.session();
		}
		Wire wire = read(userId);
		boolean usable = wire != null && wire.apiKey() != null && wire.accessToken() != null
				&& (wire.expiresAt() == null || now.isBefore(wire.expiresAt()));
		Optional<BrokerSession> session = usable
				? Optional.of(new BrokerSession(wire.apiKey(), wire.accessToken())) : Optional.empty();
		cache.put(userId, new Cached(session, usable ? wire.expiresAt() : null,
				now.plus(usable ? cacheFor : CACHE_MISSING)));
		return session;
	}

	@Override
	public void forget(long userId) {
		cache.remove(userId);
	}

	private Wire read(long userId) {
		try {
			return rest.get()
					.uri("/internal/v1/broker-sessions/{broker}/users/{userId}", broker, userId)
					.exchange((request, response) -> {
						int status = response.getStatusCode().value();
						if (status == HttpStatus.NOT_FOUND.value()) {
							return null;
						}
						if (!response.getStatusCode().is2xxSuccessful()) {
							throw new BrokerSessionException("broker-service answered HTTP " + status);
						}
						return response.bodyTo(Wire.class);
					});
		} catch (RestClientException e) {
			throw new BrokerSessionException("broker-service cannot be reached: " + e.getMostSpecificCause().getMessage());
		}
	}
}
