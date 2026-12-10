package com.algotrade.authservice.controller;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.dto.SessionView;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.security.AuthenticatedUser;

/**
 * The caller's signed-in sessions (Settings, Sessions page). Needs an access token; a user only
 * ever sees and ends their own sessions. Ending every session is {@code POST /api/auth/logout-all}.
 */
@RestController
@RequestMapping("/api/auth/sessions")
public class SessionController {

	private final RefreshTokenService refreshTokens;

	public SessionController(RefreshTokenService refreshTokens) {
		this.refreshTokens = refreshTokens;
	}

	@GetMapping
	public List<SessionView> sessions(@AuthenticationPrincipal AuthenticatedUser caller) {
		return refreshTokens.listSessions(caller.userId());
	}

	/**
	 * Ends one session: its refresh token stops working, so that browser is signed out within one
	 * access-token lifetime. 204 also when the session is unknown or already ended (idempotent).
	 */
	@DeleteMapping("/{sessionId}")
	public ResponseEntity<Void> endSession(@AuthenticationPrincipal AuthenticatedUser caller,
			@PathVariable UUID sessionId) {
		refreshTokens.revokeSession(caller.userId(), sessionId);
		return ResponseEntity.noContent().build();
	}
}
