package com.algotrade.authservice.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import com.algotrade.authservice.dto.LoginResponse;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.security.token.AccessTokenIssuer;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.signin.SignInService.ChallengeIssued;
import com.algotrade.authservice.service.signin.SignInService.Outcome;
import com.algotrade.authservice.service.signin.SignInService.SignedIn;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.token.RefreshTokenService.IssuedToken;
import com.algotrade.authservice.service.twofactor.LoginChallenges.Purpose;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Turns a sign-in outcome into the response: a session (tokens and cookie) or the next step. */
@Component
class LoginResponses {

	private final AccessTokenIssuer accessTokens;
	private final RefreshTokenService refreshTokens;
	private final RefreshTokenCookies cookies;
	private final AccessService access;

	LoginResponses(AccessTokenIssuer accessTokens, RefreshTokenService refreshTokens, RefreshTokenCookies cookies,
			AccessService access) {
		this.accessTokens = accessTokens;
		this.refreshTokens = refreshTokens;
		this.cookies = cookies;
		this.access = access;
	}

	ResponseEntity<LoginResponse> of(Outcome outcome, HttpServletRequest request, HttpServletResponse response) {
		return switch (outcome) {
			case SignedIn signedIn -> signedIn(signedIn, null, request, response);
			case ChallengeIssued challenge -> ResponseEntity.ok(challenge(challenge));
		};
	}

	/** The step that is left before a session. */
	static LoginResponse challenge(ChallengeIssued challenge) {
		return LoginResponse.challenge(challenge.purpose() == Purpose.SETUP ? LoginResponse.NEXT_TWO_FACTOR_SETUP
				: LoginResponse.NEXT_TWO_FACTOR, challenge.token(), challenge.expiresAt());
	}

	/** Starts the session: access token in the body, refresh token in the HttpOnly cookie. */
	ResponseEntity<LoginResponse> signedIn(SignedIn signedIn, List<String> backupCodes, HttpServletRequest request,
			HttpServletResponse response) {
		User user = signedIn.user();
		IssuedToken session = refreshTokens.startSession(user, ClientInfo.of(request));
		String accessToken = accessTokens.issue(user, access.accessOf(user.getId()), session.sessionId());
		cookies.set(response, session.refreshToken());
		TrustedDeviceService.Issued trust = signedIn.trust();
		return ResponseEntity.ok(new LoginResponse(LoginResponse.NEXT_APP, accessToken, "Bearer", session.sessionId(),
				null, null, trust == null ? null : trust.token(), trust == null ? null : trust.expiresAt(),
				backupCodes));
	}
}
