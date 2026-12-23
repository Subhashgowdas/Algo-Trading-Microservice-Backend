package com.algotrade.authservice.controller;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.dto.AuthResponse;
import com.algotrade.authservice.dto.LoginRequest;
import com.algotrade.authservice.dto.LoginResponse;
import com.algotrade.authservice.dto.TwoFactorDtos.ChallengeRequest;
import com.algotrade.authservice.dto.TwoFactorDtos.ConfirmSetupRequest;
import com.algotrade.authservice.dto.TwoFactorDtos.SetupView;
import com.algotrade.authservice.dto.TwoFactorDtos.VerifyRequest;
import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.exception.InvalidRefreshTokenException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.security.token.AccessTokenIssuer;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.signin.SignInService;
import com.algotrade.authservice.service.signin.SignInService.SetupDone;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.token.RefreshTokenService.Rotation;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Enrollment;
import com.algotrade.security.AuthenticatedUser;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

/**
 * Signing in and out. Login answers {@code next: app} with a session, or the step still missing
 * ({@code 2fa}, {@code 2fa-setup}) with a challenge token for {@code /login/2fa/**}. Those steps
 * are public: the challenge token is the proof of the password.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private final SignInService signIn;
	private final LoginResponses responses;
	private final UserRepository userRepository;
	private final AccessTokenIssuer accessTokens;
	private final RefreshTokenService refreshTokenService;
	private final RefreshTokenCookies refreshTokenCookies;
	private final AbuseProtectionService abuseProtection;
	private final AccessService access;

	public AuthController(SignInService signIn, LoginResponses responses, UserRepository userRepository,
			AccessTokenIssuer accessTokens, RefreshTokenService refreshTokenService,
			RefreshTokenCookies refreshTokenCookies, AbuseProtectionService abuseProtection, AccessService access) {
		this.signIn = signIn;
		this.responses = responses;
		this.userRepository = userRepository;
		this.accessTokens = accessTokens;
		this.refreshTokenService = refreshTokenService;
		this.refreshTokenCookies = refreshTokenCookies;
		this.abuseProtection = abuseProtection;
		this.access = access;
	}

	@PostMapping("/login")
	public ResponseEntity<LoginResponse> login(@Valid @RequestBody LoginRequest request,
			HttpServletRequest httpRequest, HttpServletResponse response) {
		return responses.of(signIn.password(request.email(), request.password(), request.trustToken(),
				httpRequest.getRemoteAddr()), httpRequest, response);
	}

	/** A code from the authenticator app, or a backup code. 401 CHALLENGE_EXPIRED: sign in again. */
	@PostMapping("/login/2fa/verify")
	public ResponseEntity<LoginResponse> verifyTwoFactor(@Valid @RequestBody VerifyRequest request,
			HttpServletRequest httpRequest, HttpServletResponse response) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		return responses.signedIn(signIn.verify(request.challengeToken(), request.method(), request.code(),
				request.trustDevice(), ClientInfo.of(httpRequest)), null, httpRequest, response);
	}

	/** The QR code to scan during a sign-in that requires setting up two-factor first. */
	@PostMapping("/login/2fa/setup")
	public SetupView startTwoFactorSetup(@Valid @RequestBody ChallengeRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		Enrollment enrollment = signIn.setup(request.challengeToken());
		return new SetupView(enrollment.secret(), enrollment.otpauthUri(), enrollment.account());
	}

	/** The first code from the new app: two-factor is on, the session starts, backup codes are returned once. */
	@PostMapping("/login/2fa/setup/confirm")
	public ResponseEntity<LoginResponse> confirmTwoFactorSetup(@Valid @RequestBody ConfirmSetupRequest request,
			HttpServletRequest httpRequest, HttpServletResponse response) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		SetupDone done = signIn.confirmSetup(request.challengeToken(), request.code(), request.trustDevice(),
				ClientInfo.of(httpRequest));
		return responses.signedIn(done.signedIn(), done.backupCodes(), httpRequest, response);
	}

	@PostMapping("/refresh")
	public ResponseEntity<AuthResponse> refreshToken(HttpServletRequest request, HttpServletResponse response) {
		String rawToken = refreshTokenCookies.read(request)
				.orElseThrow(() -> new InvalidRefreshTokenException("Refresh token not provided"));

		Rotation rotation = refreshTokenService.rotate(rawToken, ClientInfo.of(request)).orElse(null);
		if (rotation == null) {
			refreshTokenCookies.clear(response);
			throw new InvalidRefreshTokenException("Invalid or expired refresh token");
		}
		String accessToken = accessTokens.issue(rotation.user(), access.accessOf(rotation.user().getId()),
				rotation.token().sessionId());
		refreshTokenCookies.set(response, rotation.token().refreshToken());
		return ResponseEntity.ok(new AuthResponse(accessToken, null, "Bearer", rotation.token().sessionId()));
	}

	/**
	 * Always succeeds and always clears the cookie, even with an expired access token or an
	 * unknown refresh token: a user must always be able to log out.
	 */
	@PostMapping("/logout")
	public ResponseEntity<Map<String, String>> logout(HttpServletRequest request, HttpServletResponse response) {
		refreshTokenCookies.read(request).ifPresent(refreshTokenService::revokeIfActive);
		refreshTokenCookies.clear(response);
		return ResponseEntity.ok(Map.of("message", "Logged out successfully"));
	}

	@PostMapping("/logout-all")
	public ResponseEntity<Map<String, String>> logoutAll(@AuthenticationPrincipal AuthenticatedUser caller,
			HttpServletResponse response) {
		userRepository.findById(caller.userId())
				.ifPresent(user -> refreshTokenService.revokeAllUserTokens(user, RevokeReason.LOGOUT_ALL));
		refreshTokenCookies.clear(response);
		return ResponseEntity.ok(Map.of("message", "All sessions have been revoked"));
	}
}
