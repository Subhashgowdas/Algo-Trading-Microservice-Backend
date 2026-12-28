package com.algotrade.authservice.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Data;

/**
 * Email codes ({@code app.otp.*}). Sending is limited per email: {@code maxAttempts} emails per
 * {@code sendWindowSeconds}. {@code resendDelaySeconds} is the wait the web app shows before
 * "Resend code". Wrong codes are limited separately (app.security.abuse.code-verify-*).
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.otp")
public class OtpProperties {

	// Registration code
	private int length = 6;
	private long ttlSeconds = 600;              // 10 minutes
	private int maxAttempts = 5;                // emails per send window
	private long sendWindowSeconds = 1800;
	private long resendDelaySeconds = 60;

	// Password-reset code
	private long resetTokenTtlSeconds = 600;    // 10 minutes
	private int resetTokenMaxAttempts = 5;
	private long resetTokenSendWindowSeconds = 1800;
	private long resetTokenResendDelaySeconds = 60;
}
