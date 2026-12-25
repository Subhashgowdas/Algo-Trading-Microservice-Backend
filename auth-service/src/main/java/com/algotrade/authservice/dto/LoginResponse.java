package com.algotrade.authservice.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The result of a sign-in step. {@code next} says what the browser does now:
 * <ul>
 *   <li>{@code app}: signed in. {@code accessToken} and {@code sessionId} are set, the refresh token
 *       is in the HttpOnly cookie; {@code trustToken} too when the browser was just trusted, and
 *       {@code backupCodes} right after two-factor setup (shown once).</li>
 *   <li>{@code 2fa}: enter a code. {@code challengeToken} carries the sign-in to that step.</li>
 *   <li>{@code 2fa-setup}: set up an authenticator first (the platform requires one).</li>
 * </ul>
 */
public record LoginResponse(
		String next,
		String accessToken,
		String tokenType,
		UUID sessionId,
		String challengeToken,
		Instant challengeExpiresAt,
		String trustToken,
		Instant trustExpiresAt,
		List<String> backupCodes) {

	public static final String NEXT_APP = "app";
	public static final String NEXT_TWO_FACTOR = "2fa";
	public static final String NEXT_TWO_FACTOR_SETUP = "2fa-setup";

	public static LoginResponse challenge(String next, String token, Instant expiresAt) {
		return new LoginResponse(next, null, null, null, token, expiresAt, null, null, null);
	}
}
