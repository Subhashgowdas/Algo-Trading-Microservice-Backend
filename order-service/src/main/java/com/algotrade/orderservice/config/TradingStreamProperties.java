package com.algotrade.orderservice.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.stream.*}: the live order updates sent to open screens.
 *
 * @param timeout    a stream ends after this; the client opens a new one (with a fresh login)
 * @param keepAlive  an idle stream gets an event this often, so a dead connection is noticed
 * @param maxPerUser streams a user may have open at once (one per browser tab)
 */
@ConfigurationProperties("app.trading.stream")
public record TradingStreamProperties(
		@DefaultValue("30m") Duration timeout,
		@DefaultValue("20s") Duration keepAlive,
		@DefaultValue("10") int maxPerUser) {

	public TradingStreamProperties {
		if (keepAlive.compareTo(Duration.ofSeconds(1)) < 0 || timeout.compareTo(keepAlive) <= 0) {
			throw new IllegalArgumentException("app.trading.stream: keep-alive is at least 1 s and shorter than timeout");
		}
		if (maxPerUser < 1) {
			throw new IllegalArgumentException("app.trading.stream.max-per-user must be at least 1");
		}
	}
}
