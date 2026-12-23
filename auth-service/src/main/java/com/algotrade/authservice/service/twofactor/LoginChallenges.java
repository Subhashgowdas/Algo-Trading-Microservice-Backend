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
 * Redis holds, under its SHA-256, who signed in, what is left to do and (during setup) the new secret,
 * encrypted. A challenge expires after {@code app.two-factor.challenge-ttl} and is used once.
 * <pre>
 * auth:mfa:ch:{sha256(token)} = "1|userId|VERIFY or SETUP|expiresAtMillis|pendingSecretOrEmpty"
 * </pre>
 */
@Component
public class LoginChallenges {

	private static final String PREFIX = "auth:mfa:ch:";
	private static final String FORMAT_VERSION = "1";

	public enum Purpose {
		/** Enter a code from the authenticator app (or a backup code). */
		VERIFY,
		/** No authenticator yet and the platform requires one: set it up now. */
		SETUP
	}

	/** {@code pendingSecret}: the encrypted secret shown during setup, null until setup starts. */
	public record Challenge(long userId, Purpose purpose, Instant expiresAt, String pendingSecret) {}

	public record Issued(String token, Instant expiresAt) {}

	private final CacheService cache;
	private final Duration ttl;
	private final Clock clock;

	@Autowired
	public LoginChallenges(CacheService cache, TwoFactorProperties properties) {
		this(cache, properties.challengeTtl(), Clock.systemUTC());
	}

	LoginChallenges(CacheService cache, Duration ttl, Clock clock) {
		this.cache = cache;
		this.ttl = ttl;
		this.clock = clock;
	}

	public Issued create(long userId, Purpose purpose) {
		String token = OpaqueTokens.generate();
		Instant expiresAt = clock.instant().plus(ttl);
		write(token, new Challenge(userId, purpose, expiresAt, null));
		return new Issued(token, expiresAt);
	}

	public Optional<Challenge> find(String token) {
		if (!OpaqueTokens.isWellFormed(token)) {
			return Optional.empty();
		}
		return cache.get(key(token)).map(Object::toString).flatMap(this::parse)
				.filter(challenge -> challenge.expiresAt().isAfter(clock.instant()));
	}

	/** Keeps the setup secret with the challenge, so a reload shows the same QR code. Same expiry. */
	public void attachPendingSecret(String token, Challenge challenge, String pendingSecret) {
		write(token, new Challenge(challenge.userId(), challenge.purpose(), challenge.expiresAt(), pendingSecret));
	}

	public void consume(String token) {
		if (OpaqueTokens.isWellFormed(token)) {
			cache.delete(key(token));
		}
	}

	private void write(String token, Challenge challenge) {
		long millisLeft = Duration.between(clock.instant(), challenge.expiresAt()).toMillis();
		if (millisLeft <= 0) {
			return;
		}
		String value = String.join("|", FORMAT_VERSION, Long.toString(challenge.userId()),
				challenge.purpose().name(), Long.toString(challenge.expiresAt().toEpochMilli()),
				challenge.pendingSecret() == null ? "" : challenge.pendingSecret());
		cache.set(key(token), value, millisLeft, TimeUnit.MILLISECONDS);
	}

	private Optional<Challenge> parse(String value) {
		String[] parts = value.split("\\|", -1);
		if (parts.length != 5 || !FORMAT_VERSION.equals(parts[0])) {
			return Optional.empty();
		}
		try {
			return Optional.of(new Challenge(Long.parseLong(parts[1]), Purpose.valueOf(parts[2]),
					Instant.ofEpochMilli(Long.parseLong(parts[3])), parts[4].isEmpty() ? null : parts[4]));
		} catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
	}

	private static String key(String token) {
		return PREFIX + OpaqueTokens.sha256(token);
	}
}
