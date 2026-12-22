package com.algotrade.orderservice.instruments;

import java.time.Duration;
import java.time.LocalTime;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.instruments}: the broker's instrument list.
 *
 * @param freshFrom  the time (exchange time) the broker's new list is out; a list loaded before
 *                   the latest such time is old and is loaded again
 * @param minRows    a downloaded list with fewer rows is taken as broken, and the old one kept
 * @param retryAfter after a failed load, the wait before a search tries again by itself
 */
@ConfigurationProperties("app.instruments")
public record InstrumentProperties(
		@DefaultValue("08:30") LocalTime freshFrom,
		@DefaultValue("1000") int minRows,
		@DefaultValue("5m") Duration retryAfter) {}
