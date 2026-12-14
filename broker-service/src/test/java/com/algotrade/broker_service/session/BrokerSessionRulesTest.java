package com.algotrade.broker_service.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class BrokerSessionRulesTest {

	/** 09:30 IST on Sunday 6 Dec 2026. */
	private static final Instant MORNING = Instant.parse("2026-12-06T04:00:00Z");

	@Test
	void zerodhaEndsAtSixNextMorningIst() {
		assertThat(BrokerSessionRules.expiresAt("ZERODHA", MORNING, null))
				.isEqualTo(Instant.parse("2026-12-07T00:30:00Z"));
	}

	@Test
	void aLoginBeforeSixEndsTheSameMorning() {
		Instant fiveAmIst = Instant.parse("2026-12-05T23:30:00Z");
		assertThat(BrokerSessionRules.expiresAt("ZERODHA", fiveAmIst, null))
				.isEqualTo(Instant.parse("2026-12-06T00:30:00Z"));
	}

	@Test
	void upstoxAndFyersHaveTheirOwnResetTimes() {
		assertThat(BrokerSessionRules.expiresAt("UPSTOX", MORNING, null))
				.isEqualTo(Instant.parse("2026-12-06T22:00:00Z")); // 03:30 IST
		assertThat(BrokerSessionRules.expiresAt("FYERS", MORNING, null))
				.isEqualTo(Instant.parse("2026-12-07T01:00:00Z")); // 06:30 IST
	}

	@Test
	void dhanAndUnknownBrokersGetAtMostADay() {
		assertThat(BrokerSessionRules.expiresAt("DHAN", MORNING, null)).isEqualTo(MORNING.plus(Duration.ofHours(24)));
		assertThat(BrokerSessionRules.expiresAt("NEWBROKER", MORNING, MORNING.plus(Duration.ofDays(30))))
				.isEqualTo(MORNING.plus(Duration.ofHours(24)));
	}

	@Test
	void anEarlierExpiryFromTheAdapterWins() {
		Instant jwtExp = MORNING.plus(Duration.ofHours(20));
		assertThat(BrokerSessionRules.expiresAt("ANGELONE", MORNING, jwtExp)).isEqualTo(jwtExp);
		assertThat(BrokerSessionRules.expiresAt("ZERODHA", MORNING, MORNING.minusSeconds(1)))
				.isEqualTo(Instant.parse("2026-12-07T00:30:00Z")); // nonsense from the adapter is ignored
	}
}
