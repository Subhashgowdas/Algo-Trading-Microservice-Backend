package com.algotrade.authservice.service.twofactor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.algotrade.authservice.auth.config.TwoFactorProperties;
import com.algotrade.authservice.util.OpaqueTokens;
import com.algotrade.common.cache.CacheService;

/**
 * The step between a correct password and the two-factor code. The browser holds a random token;
 * Redis holds, under its SHA-256, who signed in, when, and what is left to do. A challenge expires after
 * {@code app.two-factor.challenge-ttl} ({@code setup-ttl} while adding the app) and is used once.
 * <pre>
 * auth:mfa:ch:{sha256(token)} = "2|userId|VERIFY or SETUP|issuedAtMillis|expiresAtMillis"
 * </pre>
 */
@Component
public class LoginChallenges {

	private static final String PREFIX = "auth:mfa:ch:";
	private static final String FORMAT_VERSION = "2";

	public enum Purpose {
		/** Enter a code from the authenticator app (or a backup code). */
		VERIFY,
		/** No authenticator yet and the platform requires one: set it up now. */
		SETUP
	}

	public record Challenge(long userId, Purpose purpose, Instant issuedAt, Instant expiresAt) {}

	public record Issued(String token, Instant expiresAt) {}

	private final CacheService cache;
	private final Duration ttl;
	private final Duration setupTtl;
	private final Clock clock;

	@Autowired
	public LoginChallenges(CacheService cache, TwoFactorProperties properties) {
		this(cache, properties.challengeTtl(), properties.setupTtl(), Clock.systemUTC());
	}

	LoginChallenges(CacheService cache, Duration ttl, Duration setupTtl, Clock clock) {
		this.cache = cache;
		this.ttl = ttl;
		this.setupTtl = setupTtl;
		this.clock = clock;
	}

	public Issued create(long userId, Purpose purpose) {
		String token = OpaqueTokens.generate();
		Duration validFor = purpose == Purpose.SETUP ? setupTtl : ttl;
		Instant issuedAt = clock.instant();
		Instant expiresAt = issuedAt.plus(validFor);
		cache.set(key(token), String.join("|", FORMAT_VERSION, Long.toString(userId), purpose.name(),
				Long.toString(issuedAt.toEpochMilli()), Long.toString(expiresAt.toEpochMilli())),
				validFor.toMillis(), TimeUnit.MILLISECONDS);
		return new Issued(token, expiresAt);
	}

	public Optional<Challenge> find(String token) {
		if (!OpaqueTokens.isWellFormed(token)) {
			return Optional.empty();
		}
		return cache.get(key(token)).map(Object::toString).flatMap(this::parse)
				.filter(challenge -> challenge.expiresAt().isAfter(clock.instant()));
	}

	public void consume(String token) {
		if (OpaqueTokens.isWellFormed(token)) {
			cache.delete(key(token));
		}
	}

	private Optional<Challenge> parse(String value) {
		String[] parts = value.split("\\|", -1);
		if (parts.length != 5 || !FORMAT_VERSION.equals(parts[0])) {
			return Optional.empty();
		}
		try {
			return Optional.of(new Challenge(Long.parseLong(parts[1]), Purpose.valueOf(parts[2]),
					Instant.ofEpochMilli(Long.parseLong(parts[3])), Instant.ofEpochMilli(Long.parseLong(parts[4]))));
		} catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
	}

	private static String key(String token) {
		return PREFIX + OpaqueTokens.sha256(token);
	}
}
