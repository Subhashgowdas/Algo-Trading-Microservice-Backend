package com.algotrade.broker_service.session;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class SessionStateTest {

	private static final Instant NOW = Instant.parse("2026-12-07T00:00:00Z");
	private static final Duration TEN_MINUTES = Duration.ofMinutes(10);

	@Test
	void statesByTimeLeft() {
		assertThat(SessionState.of(NOW.plus(Duration.ofHours(2)), true, NOW, TEN_MINUTES)).isEqualTo(SessionState.LIVE);
		assertThat(SessionState.of(NOW.plus(Duration.ofMinutes(9)), true, NOW, TEN_MINUTES))
				.isEqualTo(SessionState.EXPIRING_SOON);
		assertThat(SessionState.of(NOW.plusSeconds(20), true, NOW, TEN_MINUTES))
				.as("within the clock skew counts as ended").isEqualTo(SessionState.EXPIRED);
		assertThat(SessionState.of(null, true, NOW, TEN_MINUTES)).isEqualTo(SessionState.EXPIRED);
		assertThat(SessionState.of(null, false, NOW, TEN_MINUTES)).isEqualTo(SessionState.NOT_CONNECTED);
	}
}
