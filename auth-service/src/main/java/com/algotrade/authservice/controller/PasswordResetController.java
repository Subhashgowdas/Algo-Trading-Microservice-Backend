package com.algotrade.authservice.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.auth.config.OtpProperties;
import com.algotrade.authservice.dto.CodeSentResponse;
import com.algotrade.authservice.dto.EmailRequest;
import com.algotrade.authservice.dto.ResetCodeRequest;
import com.algotrade.authservice.dto.ResetPasswordRequest;
import com.algotrade.authservice.dto.ResetTokenResponse;
import com.algotrade.authservice.service.password.PasswordResetService;
import com.algotrade.authservice.service.password.PasswordResetService.ResetToken;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * Forgotten password: request a code (same answer for every email), trade the code for a reset
 * token, set the new password. Setting it signs out every session.
 */
@RestController
@RequestMapping("/api/auth")
public class PasswordResetController {

	private final PasswordResetService reset;
	private final AbuseProtectionService abuseProtection;
	private final OtpProperties otpProperties;

	public PasswordResetController(PasswordResetService reset, AbuseProtectionService abuseProtection,
			OtpProperties otpProperties) {
		this.reset = reset;
		this.abuseProtection = abuseProtection;
		this.otpProperties = otpProperties;
	}

	@PostMapping("/forgot-password")
	public CodeSentResponse forgotPassword(@Valid @RequestBody EmailRequest request, HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		reset.requestCode(request.email());
		return new CodeSentResponse("If the email has an account, a reset code is on its way.",
				System.currentTimeMillis() + otpProperties.getResetTokenTtlSeconds() * 1000L,
				otpProperties.getResetTokenResendDelaySeconds());
	}

	@PostMapping("/reset-password/verify-code")
	public ResetTokenResponse verifyResetCode(@Valid @RequestBody ResetCodeRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		ResetToken token = reset.verifyCode(request.email(), request.code());
		return new ResetTokenResponse(token.token(), token.expiresAt());
	}

	/** 204. 400 WEAK_PASSWORD or PASSWORD_REUSED keep the token for another try; 410 RESET_EXPIRED does not. */
	@PostMapping("/reset-password")
	public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request,
			HttpServletRequest httpRequest) {
		abuseProtection.checkCodeEndpointAllowed(httpRequest.getRemoteAddr());
		reset.reset(request.resetToken(), request.newPassword(), httpRequest.getRemoteAddr());
		return ResponseEntity.noContent().build();
	}
}
