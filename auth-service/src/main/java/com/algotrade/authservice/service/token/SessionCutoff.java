package com.algotrade.authservice.service.token;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Sessions end every day at a fixed time ({@code app.auth.daily-cutoff}, default 06:00 in
 * {@code app.auth.zone}, Asia/Kolkata), like broker and exchange API sessions. A refresh token never
 * outlives the first cutoff after its session started. An empty cutoff turns this off.
 */
@Component
public class SessionCutoff {

	private final LocalTime cutoff;
	private final ZoneId zone;

	public SessionCutoff(@Value("${app.auth.daily-cutoff:06:00}") String cutoff,
			@Value("${app.auth.zone:Asia/Kolkata}") String zone) {
		this.cutoff = StringUtils.hasText(cutoff) ? LocalTime.parse(cutoff.trim()) : null;
		this.zone = ZoneId.of(zone);
	}

	public static SessionCutoff none() {
		return new SessionCutoff("", "UTC");
	}

	/** The first cutoff strictly after {@code sessionStart}, or {@link Instant#MAX} when turned off. */
	public Instant after(Instant sessionStart) {
		if (cutoff == null) {
			return Instant.MAX;
		}
		ZonedDateTime start = sessionStart.atZone(zone);
		ZonedDateTime candidate = start.toLocalDate().atTime(cutoff).atZone(zone);
		if (!candidate.isAfter(start)) {
			candidate = start.toLocalDate().plusDays(1).atTime(cutoff).atZone(zone);
		}
		return candidate.toInstant();
	}

	/** The earlier of {@code expiry} and the session's cutoff. */
	public Instant cap(Instant sessionStart, Instant expiry) {
		Instant end = after(sessionStart);
		return end.isBefore(expiry) ? end : expiry;
	}
}
