package com.algotrade.authservice.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One signed-in session of the caller (Settings, Sessions page).
 *
 * @param sessionId  stable across token refreshes; {@code AuthResponse.sessionId} of the login
 * @param startedAt  when the user logged in
 * @param lastUsedAt the latest token refresh (at most one access-token lifetime ago while in use)
 * @param expiresAt  when the session ends unless it is used again
 * @param userAgent  the browser that last used it, may be null
 * @param ipAddress  the address that last used it, may be null
 */
public record SessionView(
		UUID sessionId,
		Instant startedAt,
		Instant lastUsedAt,
		Instant expiresAt,
		String userAgent,
		String ipAddress) {
}
