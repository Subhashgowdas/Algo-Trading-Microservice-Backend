package com.algotrade.authservice.auth.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * How emails leave the request: on a small background queue, retried on failure.
 *
 * @param senderThreads emails sent at the same time
 * @param queueCapacity emails waiting to be sent; when full, the request fails with 503
 *                      EMAIL_UNAVAILABLE instead of piling up during an outage
 * @param maxAttempts   tries per email, the first included
 * @param retryDelay    wait before the first retry; doubles for each later retry
 */
@Validated
@ConfigurationProperties(prefix = "app.email.delivery")
public record EmailDeliveryProperties(
		@DefaultValue("2") @Min(1) @Max(16) int senderThreads,
		@DefaultValue("100") @Min(1) int queueCapacity,
		@DefaultValue("3") @Min(1) @Max(10) int maxAttempts,
		@DefaultValue("2s") @NotNull Duration retryDelay) {
}
