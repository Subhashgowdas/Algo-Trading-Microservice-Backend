package com.algotrade.authservice.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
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
import com.algotrade.authservice.entiry.EntityStatus;
import com.algotrade.authservice.entiry.User;
import com.algotrade.authservice.exception.EmailAlreadyExistsException;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.InvalidRefreshTokenException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.PasswordVerifier;
import com.algotrade.authservice.security.RefreshTokenCookies;
import com.algotrade.authservice.service.jwt.JwtService;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.password.PasswordStrengthService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.token.RefreshTokenService.Rotation;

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
	private final JwtService jwtService;
	private final RefreshTokenService refreshTokenService;
	private final RefreshTokenCookies refreshTokenCookies;
	private final AbuseProtectionService abuseProtection;
	private final OtpProperties otpProperties;

	public AuthController(OtpService otpService,
			UserRepository userRepository,
			PasswordEncoder passwordEncoder,
			PasswordVerifier passwordVerifier,
			PasswordStrengthService passwordStrengthService,
			JwtService jwtService,
			RefreshTokenService refreshTokenService,
			RefreshTokenCookies refreshTokenCookies,
			AbuseProtectionService abuseProtection,
			OtpProperties otpProperties) {
		this.otpService = otpService;
		this.userRepository = userRepository;
		this.passwordEncoder = passwordEncoder;
		this.passwordVerifier = passwordVerifier;
		this.passwordStrengthService = passwordStrengthService;
		this.jwtService = jwtService;
		this.refreshTokenService = refreshTokenService;
		this.refreshTokenCookies = refreshTokenCookies;
		this.abuseProtection = abuseProtection;
		this.otpProperties = otpProperties;
	}

	// --- Registration ---

	@PostMapping("/register/initiate")
	public ResponseEntity<Map<String, Object>> initiateRegistration(@Valid @RequestBody RegisterInitiateRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		if (userRepository.existsByEmail(request.email())) {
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
			throw new IllegalArgumentException("Password is too weak");
		}

		if (!otpService.verifyOtp(request.email(), request.otp())) {
			throw new InvalidOtpException("Invalid or expired OTP");
		}

		User user = User.builder()
				.email(request.email())
				.password(passwordEncoder.encode(request.password()))
				.role("ROLE_USER")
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
			abuseProtection.recordLoginFailure(request.email());
			throw new BadCredentialsException(INVALID_CREDENTIALS);
		}
		abuseProtection.recordLoginSuccess(request.email());

		String accessToken = jwtService.generateAccessToken(user.getId(), user.getEmail(), List.of(user.getRole()));
		refreshTokenCookies.set(response, refreshTokenService.createRefreshToken(user));
		return ResponseEntity.ok(new AuthResponse(accessToken, null, "Bearer"));
	}

	@PostMapping("/refresh")
	public ResponseEntity<AuthResponse> refreshToken(HttpServletRequest request, HttpServletResponse response) {
		String rawToken = refreshTokenCookies.read(request)
				.orElseThrow(() -> new InvalidRefreshTokenException("Refresh token not provided"));

		Rotation rotation = refreshTokenService.rotate(rawToken).orElse(null);
		if (rotation == null) {
			refreshTokenCookies.clear(response);
			throw new InvalidRefreshTokenException("Invalid or expired refresh token");
		}

		User user = rotation.user();
		String accessToken = jwtService.generateAccessToken(user.getId(), user.getEmail(), List.of(user.getRole()));
		refreshTokenCookies.set(response, rotation.refreshToken());
		return ResponseEntity.ok(new AuthResponse(accessToken, null, "Bearer"));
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
	public ResponseEntity<Map<String, String>> logoutAll(HttpServletResponse response) {
		Authentication auth = SecurityContextHolder.getContext().getAuthentication();
		String email = (String) auth.getPrincipal();
		userRepository.findByEmail(email).ifPresent(refreshTokenService::revokeAllUserTokens);
		refreshTokenCookies.clear(response);
		return ResponseEntity.ok(Map.of("message", "All sessions have been revoked"));
	}

	// --- Password reset ---

	@PostMapping("/forgot-password")
	public ResponseEntity<Map<String, String>> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		boolean exists = userRepository.existsByEmailAndStatus(request.email(), EntityStatus.ACTV);

		if (!exists) {
			return ResponseEntity.badRequest()
					.body(Map.of("message", "Email not registered"));
		}

		otpService.sendResetToken(request.email());
		return ResponseEntity.ok(Map.of("message", "Reset OTP has been sent to your email"));
	}

	@PostMapping("/reset-password")
	public ResponseEntity<Map<String, String>> resetPassword(@Valid @RequestBody ResetPasswordRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());

		if (!passwordStrengthService.isStrong(request.newPassword())) {
			throw new IllegalArgumentException("Password is too weak");
		}

		if (!otpService.verifyResetToken(request.email(), request.token())) {
			throw new InvalidOtpException("Invalid or expired reset OTP");
		}

		User user = userRepository.findByEmail(request.email())
				.orElseThrow(() -> new InvalidOtpException("Invalid or expired reset OTP"));

		user.setPassword(passwordEncoder.encode(request.newPassword()));
		userRepository.save(user);

		// Force logout everywhere and clear any login lockout for the account.
		refreshTokenService.revokeAllUserTokens(user);
		abuseProtection.recordLoginSuccess(request.email());

		return ResponseEntity.ok(Map.of("message", "Password has been reset successfully."));
	}
}
