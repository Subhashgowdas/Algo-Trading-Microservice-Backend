package com.algotrade.notification.config;

import java.net.URI;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import com.algotrade.notification.clients.TradingMode;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/** {@code app.*}; what each value means is said in application.yaml. */
@Validated
@ConfigurationProperties("app")
public record NotificationProperties(@NotNull ZoneId zone, @NotNull @Valid Outbox outbox, @NotNull @Valid Reports reports,
		@NotNull @Valid Alerts alerts, @NotNull @Valid Unsubscribe unsubscribe, @NotNull @Valid Services services) {

	/** @param retryAfter waits between tries; an email that fails once more than there are waits is FAILED */
	public record Outbox(@NotNull Duration checkEvery, @Min(1) int batch, @NotNull List<Duration> retryAfter,
			@NotNull Duration stuckAfter, @NotNull Duration keepFor) {}

	/** @param catchUp missed reports of a kind still sent after a downtime, the latest ones */
	public record Reports(@NotNull Duration checkEvery, @NotEmpty Set<TradingMode> sides, @Min(1) int catchUp,
			@NotNull @Valid Schedule daily, @NotNull @Valid Schedule weekly) {}

	/** @param day the weekday it is sent on; null: every day */
	public record Schedule(boolean enabled, @NotNull LocalTime at, DayOfWeek day) {}

	/**
	 * @param events for each alert template, the journal lines it is sent for (order-service's JournalEvent)
	 * @param prices price alerts too
	 */
	public record Alerts(@NotNull Duration checkEvery, @NotEmpty Set<TradingMode> sides,
			@NotNull Map<String, Set<String>> events, boolean prices) {}

	/** @param publicUrl where the internet reaches this service; null: emails carry no unsubscribe link */
	public record Unsubscribe(URI publicUrl, @NotNull String secret) {}

	public record Services(@NotNull URI orderServiceUrl, @NotNull URI authServiceUrl, String internalApiKey,
			@NotNull Duration connectTimeout, @NotNull Duration readTimeout) {}
}
