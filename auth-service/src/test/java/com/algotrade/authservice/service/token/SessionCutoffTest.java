package com.algotrade.authservice.service.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/** Sessions end at 06:00 IST (00:30 UTC), the first one after the login. */
class SessionCutoffTest {

	private final SessionCutoff cutoff = new SessionCutoff("06:00", "Asia/Kolkata");

	@Test
	void aDaytimeLoginEndsAtSixTheNextMorning() {
		assertThat(cutoff.after(Instant.parse("2026-12-23T04:30:00Z"))) // 10:00 IST
				.isEqualTo(Instant.parse("2026-12-24T00:30:00Z"));
	}

	@Test
	void anEarlyMorningLoginEndsAtSixTheSameMorning() {
		assertThat(cutoff.after(Instant.parse("2026-12-22T23:00:00Z"))) // 04:30 IST on the 23rd
				.isEqualTo(Instant.parse("2026-12-23T00:30:00Z"));
	}

	@Test
	void aLoginAtExactlySixLastsADay() {
		assertThat(cutoff.after(Instant.parse("2026-12-23T00:30:00Z")))
				.isEqualTo(Instant.parse("2026-12-24T00:30:00Z"));
	}

	@Test
	void capKeepsTheEarlierEnd() {
		Instant login = Instant.parse("2026-12-23T04:30:00Z");
		assertThat(cutoff.cap(login, login.plusSeconds(7 * 86_400))).isEqualTo(Instant.parse("2026-12-24T00:30:00Z"));
		assertThat(cutoff.cap(login, login.plusSeconds(60))).isEqualTo(login.plusSeconds(60));
	}

	@Test
	void anEmptyCutoffTurnsItOff() {
		Instant expiry = Instant.parse("2026-12-30T04:30:00Z");
		assertThat(SessionCutoff.none().cap(Instant.parse("2026-12-23T04:30:00Z"), expiry)).isEqualTo(expiry);
	}
}
