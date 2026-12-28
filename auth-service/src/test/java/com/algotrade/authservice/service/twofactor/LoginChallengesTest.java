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
		return new LoginChallenges(cache, Duration.ofMinutes(10), Duration.ofMinutes(30), Clock.fixed(time, ZoneOffset.UTC));
	}

	@Test
	void storesOnlyAHashOfTheTokenAndReadsItBack() {
		LoginChallenges.Issued issued = at(NOW).create(7, Purpose.VERIFY);

		assertThat(cache.keys()).singleElement().asString().startsWith("auth:mfa:ch:").doesNotContain(issued.token());
		assertThat(at(NOW).find(issued.token())).hasValueSatisfying(c -> {
			assertThat(c.userId()).isEqualTo(7);
			assertThat(c.purpose()).isEqualTo(Purpose.VERIFY);
			assertThat(c.issuedAt()).isEqualTo(NOW);
		});
	}

	@Test
	void expiresAndIsUsedOnce() {
		LoginChallenges.Issued issued = at(NOW).create(7, Purpose.VERIFY);

		assertThat(at(NOW.plus(Duration.ofMinutes(11))).find(issued.token())).isEmpty();
		at(NOW).consume(issued.token());
		assertThat(at(NOW).find(issued.token())).isEmpty();
	}

	/** The app may first have to be installed. */
	@Test
	void settingUpMayTakeLonger() {
		LoginChallenges.Issued issued = at(NOW).create(7, Purpose.SETUP);

		assertThat(issued.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(30)));
		assertThat(at(NOW.plus(Duration.ofMinutes(29))).find(issued.token())).isPresent();
		assertThat(at(NOW.plus(Duration.ofMinutes(31))).find(issued.token())).isEmpty();
	}

	@Test
	void ignoresMalformedTokens() {
		assertThat(at(NOW).find(null)).isEmpty();
		assertThat(at(NOW).find("not a token!")).isEmpty();
		assertThat(at(NOW).find("x".repeat(500))).isEmpty();
	}
}
