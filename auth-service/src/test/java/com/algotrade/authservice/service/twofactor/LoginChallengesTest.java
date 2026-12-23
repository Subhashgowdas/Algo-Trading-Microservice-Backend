package com.algotrade.authservice.service.twofactor;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.algotrade.authservice.service.twofactor.LoginChallenges.Purpose;
import com.algotrade.authservice.support.MapCache;

class LoginChallengesTest {

	private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
	private final MapCache cache = new MapCache();

	private LoginChallenges at(Instant time) {
		return new LoginChallenges(cache, Duration.ofMinutes(10), Clock.fixed(time, ZoneOffset.UTC));
	}

	@Test
	void storesOnlyAHashOfTheTokenAndReadsItBack() {
		LoginChallenges.Issued issued = at(NOW).create(7, Purpose.VERIFY);

		assertThat(cache.keys()).singleElement().asString().startsWith("auth:mfa:ch:").doesNotContain(issued.token());
		assertThat(at(NOW).find(issued.token())).hasValueSatisfying(c -> {
			assertThat(c.userId()).isEqualTo(7);
			assertThat(c.purpose()).isEqualTo(Purpose.VERIFY);
			assertThat(c.pendingSecret()).isNull();
		});
	}

	@Test
	void expiresAndIsUsedOnce() {
		LoginChallenges.Issued issued = at(NOW).create(7, Purpose.SETUP);

		assertThat(at(NOW.plus(Duration.ofMinutes(11))).find(issued.token())).isEmpty();
		at(NOW).consume(issued.token());
		assertThat(at(NOW).find(issued.token())).isEmpty();
	}

	@Test
	void keepsThePendingSecretWithTheSameExpiry() {
		LoginChallenges challenges = at(NOW);
		LoginChallenges.Issued issued = challenges.create(7, Purpose.SETUP);
		challenges.attachPendingSecret(issued.token(), challenges.find(issued.token()).orElseThrow(), "v1.secret");

		assertThat(challenges.find(issued.token())).hasValueSatisfying(c -> {
			assertThat(c.pendingSecret()).isEqualTo("v1.secret");
			assertThat(c.expiresAt()).isEqualTo(issued.expiresAt());
		});
	}

	@Test
	void ignoresMalformedTokens() {
		assertThat(at(NOW).find(null)).isEmpty();
		assertThat(at(NOW).find("not a token!")).isEmpty();
		assertThat(at(NOW).find("x".repeat(500))).isEmpty();
	}
}
