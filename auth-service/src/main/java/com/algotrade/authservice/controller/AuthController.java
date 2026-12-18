package com.algotrade.authservice.controller;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.dto.AuthResponse;
import com.algotrade.authservice.dto.ForgotPasswordRequest;
import com.algotrade.authservice.dto.LoginRequest;
import com.algotrade.authservice.dto.RegisterCompleteRequest;
import com.algotrade.authservice.dto.RegisterInitiateRequest;
import com.algotrade.authservice.dto.ResetPasswordRequest;
import com.algotrade.authservice.dto.RoleAdminDtos.SignupRoleView;
import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.EmailAlreadyExistsException;
import com.algotrade.authservice.exception.EmailNotRegisteredException;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.InvalidRefreshTokenException;
import com.algotrade.authservice.exception.WeakPasswordException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.PasswordVerifier;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.security.token.AccessTokenIssuer;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.password.PasswordStrengthService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.token.RefreshTokenService.IssuedToken;
import com.algotrade.authservice.service.token.RefreshTokenService.Rotation;
import com.algotrade.security.AuthenticatedUser;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

	private static final String INVALID_CREDENTIALS = "Invalid email or password";

	private final OtpService otpService;
	private final UserRepository userRepository;
	private final PasswordEncoder passwordEncoder;
	private final PasswordVerifier passwordVerifier;
	private final PasswordStrengthService passwordStrengthService;
	private final AccessTokenIssuer accessTokens;
	private final RefreshTokenService refreshTokenService;
	private final RefreshTokenCookies refreshTokenCookies;
	private final AbuseProtectionService abuseProtection;
	private final OtpProperties otpProperties;
	private final AccessService access;

	public AuthController(OtpService otpService,
			UserRepository userRepository,
			PasswordEncoder passwordEncoder,
			PasswordVerifier passwordVerifier,
			PasswordStrengthService passwordStrengthService,
			AccessTokenIssuer accessTokens,
			RefreshTokenService refreshTokenService,
			RefreshTokenCookies refreshTokenCookies,
			AbuseProtectionService abuseProtection,
			OtpProperties otpProperties,
			AccessService access) {
		this.otpService = otpService;
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.passwordVerifier = passwordVerifier;
		this.passwordStrengthService = passwordStrengthService;
		this.accessTokens = accessTokens;
		this.refreshTokenService = refreshTokenService;
		this.refreshTokenCookies = refreshTokenCookies;
		this.abuseProtection = abuseProtection;
		this.otpProperties = otpProperties;
		this.access = access;
	}

	// --- Registration ---

	/** Roles a new user may pick on the sign-up page; never an admin role. */
	@GetMapping("/register/roles")
	public List<SignupRoleView> signupRoles() {
		return access.signupRoles();
	}

	@PostMapping("/register/initiate")
	public ResponseEntity<Map<String, Object>> initiateRegistration(@Valid @RequestBody RegisterInitiateRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		// Any status: a blocked or deleted account still owns its email.
		if (userRepository.existsByEmailInAnyStatus(request.email())) {
			throw new EmailAlreadyExistsException("Email already registered");
		}
		otpService.sendOtp(request.email());
		long expiryMillis = System.currentTimeMillis() + otpProperties.getTtlSeconds() * 1000L;
		return ResponseEntity.ok(Map.of(
				"message", "OTP sent to email",
				"otpExpiryTimestamp", expiryMillis,
				"resendCooldownSeconds", otpProperties.getResendDelaySeconds()
				));
	}

	@PostMapping("/register/complete")
	public ResponseEntity<Map<String, String>> completeRegistration(@Valid @RequestBody RegisterCompleteRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());

		if (!passwordStrengthService.isStrong(request.password())) {
			throw new WeakPasswordException();
		}
		// Before the code is checked, so a refused role does not use up the user's code.
		Role role = access.signupRole(request.role());

		if (!otpService.verifyOtp(request.email(), request.otp())) {
			throw new InvalidOtpException("Invalid or expired OTP");
		}
		// Checked again: the email may have been registered since the code was sent. Without this
		// the unique index rejects the insert and the caller gets a 500 instead of a 409.
		if (userRepository.existsByEmailInAnyStatus(request.email())) {
			throw new EmailAlreadyExistsException("Email already registered");
		}

		User user = User.builder()
				.email(request.email())
				.password(passwordEncoder.encode(request.password()))
				.roles(new HashSet<>(Set.of(role)))
				.build();
		userRepository.save(user);

		return ResponseEntity.ok(Map.of("message", "Registration successful"));
	}

	// --- Session ---

	@PostMapping("/login")
	public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
			HttpServletRequest httpRequest, HttpServletResponse response) {
		abuseProtection.checkLoginAllowed(request.email(), httpRequest.getRemoteAddr());

		User user = userRepository.findByEmail(request.email()).orElse(null);
		// Same bcrypt cost whether or not the account exists, so timing reveals nothing.
		if (!passwordVerifier.matches(request.password(), user == null ? null : user.getPassword())) {
			abuseProtection.recordLoginFailure(request.email(), httpRequest.getRemoteAddr());
			throw new BadCredentialsException(INVALID_CREDENTIALS);
		}
		abuseProtection.recordLoginSuccess(request.email(), httpRequest.getRemoteAddr());

		IssuedToken session = refreshTokenService.startSession(user, ClientInfo.of(httpRequest));
		return tokens(user, session, response);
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
		return tokens(rotation.user(), rotation.token(), response);
	}

	/** Access token in the body, refresh token in the HttpOnly cookie. */
	private ResponseEntity<AuthResponse> tokens(User user, IssuedToken session, HttpServletResponse response) {
		String accessToken = accessTokens.issue(user, access.accessOf(user.getId()), session.sessionId());
		refreshTokenCookies.set(response, session.refreshToken());
		return ResponseEntity.ok(new AuthResponse(accessToken, null, "Bearer", session.sessionId()));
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

	// --- Password reset ---

	@PostMapping("/forgot-password")
	public ResponseEntity<Map<String, String>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		if (!userRepository.existsByEmail(request.email())) {
			throw new EmailNotRegisteredException();
		}

		otpService.sendResetToken(request.email());
		return ResponseEntity.ok(Map.of("message", "Reset OTP has been sent to your email"));
	}

	@PostMapping("/reset-password")
	public ResponseEntity<Map<String, String>> resetPassword(@Valid @RequestBody ResetPasswordRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());

		if (!passwordStrengthService.isStrong(request.newPassword())) {
			throw new WeakPasswordException();
		}

		if (!otpService.verifyResetToken(request.email(), request.token())) {
			throw new InvalidOtpException("Invalid or expired reset OTP");
		}

		User user = userRepository.findByEmail(request.email())
				.orElseThrow(() -> new InvalidOtpException("Invalid or expired reset OTP"));

		user.setPassword(passwordEncoder.encode(request.newPassword()));
		userRepository.save(user);

		// Force logout everywhere and clear any login lockout for the account.
		refreshTokenService.revokeAllUserTokens(user, RevokeReason.PASSWORD_RESET);
		abuseProtection.recordLoginSuccess(request.email(), httpRequest.getRemoteAddr());

		return ResponseEntity.ok(Map.of("message", "Password has been reset successfully."));
	}
}
