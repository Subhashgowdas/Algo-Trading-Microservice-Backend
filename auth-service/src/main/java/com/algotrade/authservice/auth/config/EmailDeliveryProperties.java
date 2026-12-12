package com.algotrade.authservice.auth.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * How emails are sent. The request waits until the mail server has accepted the email, so the
 * user is told "code sent" only when it really was.
 *
 * @param senderThreads emails sent at the same time (protects the mail server and its rate limits)
 * @param queueCapacity requests waiting for a free sender; when full, 503 EMAIL_UNAVAILABLE at once
 * @param maxAttempts   tries per email, the first included; a rejected login is never retried
 * @param retryDelay    wait before the first retry; doubles for each later retry
 * @param sendTimeout   longest a request waits for its email, queueing and retries included. Keep it
 *                      below the web app's upstream timeout (UPSTREAM_TIMEOUT_MS, 15s)
 */
@Validated
@ConfigurationProperties(prefix = "app.email.delivery")
public record EmailDeliveryProperties(
		@DefaultValue("4") @Min(1) @Max(32) int senderThreads,
		@DefaultValue("20") @Min(1) int queueCapacity,
		@DefaultValue("2") @Min(1) @Max(5) int maxAttempts,
		@DefaultValue("1s") @NotNull Duration retryDelay,
		@DefaultValue("10s") @NotNull Duration sendTimeout) {
}
