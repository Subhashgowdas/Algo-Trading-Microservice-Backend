package com.algotrade.marketdata.kite;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.marketdata.kite.MarketDataException.Reason;

/**
 * Kite sessions from broker-service's internal API ({@code GET /internal/v1/broker-sessions/ZERODHA/users/{id}}),
 * kept for {@code cache-for} so a read does not wait on a second service each time. A session Kite
 * refuses is forgotten at once ({@link #forget}). broker-service down is not "not logged in": it
 * throws UNAVAILABLE.
 */
public class BrokerServiceKiteSessions implements KiteSessions {

	static final String HEADER = "X-Internal-Key";
	/** A missing session is asked for again soon: the user may be logging in right now. */
	static final Duration CACHE_MISSING = Duration.ofSeconds(5);

	record Wire(String apiKey, String accessToken, Instant expiresAt) {
		@Override
		public String toString() {
			return "Wire[apiKey=" + apiKey + ", accessToken=***]";
		}
	}

	private record Cached(Optional<KiteSession> session, Instant expiresAt, Instant until) {}

	private final RestClient rest;
	private final BrokerServiceProperties properties;
	private final Clock clock;
	private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

	public BrokerServiceKiteSessions(BrokerServiceProperties properties, Clock clock) {
		if (!properties.hasKey()) {
			throw new IllegalStateException("Zerodha data needs app.broker-service.internal-api-key (INTERNAL_API_KEY, "
					+ "at least 32 characters, the same value as in broker-service)");
		}
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(properties.timeout()).build());
		factory.setReadTimeout(properties.timeout());
		this.rest = RestClient.builder()
				.baseUrl(properties.url().toString())
				.requestFactory(factory)
				.defaultHeader(HEADER, properties.internalApiKey().trim())
				.build();
		this.properties = properties;
		this.clock = clock;
	}

	@Override
	public Optional<KiteSession> find(long userId) {
		Instant now = clock.instant();
		Cached cached = cache.get(userId);
		if (cached != null && now.isBefore(cached.until())
				&& (cached.expiresAt() == null || now.isBefore(cached.expiresAt()))) {
			return cached.session();
		}
		Optional<KiteSession> session;
		Instant expiresAt = null;
		try {
			Wire wire = rest.get()
					.uri("/internal/v1/broker-sessions/ZERODHA/users/{userId}", userId)
					.exchange((request, response) -> {
						if (response.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
							return null;
						}
						if (!response.getStatusCode().is2xxSuccessful()) {
							throw new MarketDataException(Reason.UNAVAILABLE,
									"broker-service answered HTTP " + response.getStatusCode().value());
						}
						return response.bodyTo(Wire.class);
					});
			if (wire == null || wire.apiKey() == null || wire.accessToken() == null
					|| (wire.expiresAt() != null && !now.isBefore(wire.expiresAt()))) {
				session = Optional.empty();
			} else {
				session = Optional.of(new KiteSession(wire.apiKey(), wire.accessToken()));
				expiresAt = wire.expiresAt();
			}
		} catch (RestClientException e) {
			throw new MarketDataException(Reason.UNAVAILABLE,
					"broker-service cannot be reached: " + e.getMostSpecificCause().getMessage());
		}
		Duration keep = session.isPresent() ? properties.cacheFor() : CACHE_MISSING;
		cache.put(userId, new Cached(session, expiresAt, now.plus(keep)));
		return session;
	}

	@Override
	public void forget(long userId) {
		cache.remove(userId);
	}
}
