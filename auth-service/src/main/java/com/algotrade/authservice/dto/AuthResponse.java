package com.algotrade.authservice.dto;

import java.util.UUID;

/**
 * @param sessionId the signed-in session (stable across refreshes); the BFF keeps it to mark the
 *                  current session on the Sessions page and to end only its own session on logout
 */
public record AuthResponse(
		String accessToken,
		String refreshToken,
		String tokenType,
		UUID sessionId
		) {}
