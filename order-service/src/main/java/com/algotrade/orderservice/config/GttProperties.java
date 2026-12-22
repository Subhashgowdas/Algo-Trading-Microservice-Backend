package com.algotrade.orderservice.config;

import java.math.BigDecimal;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.gtt.*}: how GTTs (Zerodha's good-till-triggered orders) are placed and watched.
 * <p>
 * A GTT's orders are limit orders. The stop leg's limit is set {@code stopLimitPercent} beyond the
 * stop so it fills in a fast fall; a gap past even that leaves it unfilled, and after
 * {@code stopFillWait} AlgoTrade cancels it and closes the position at market.
 *
 * @param stopLimitPercent how far beyond the stop the stop leg's limit is, in percent (0.1 to 5)
 * @param checkEvery       how often an active GTT is read from the broker
 * @param stopFillWait     how long an order placed by the stop leg may stay unfilled
 */
@ConfigurationProperties("app.trading.gtt")
public record GttProperties(
		@DefaultValue("1") BigDecimal stopLimitPercent,
		@DefaultValue("5s") Duration checkEvery,
		@DefaultValue("30s") Duration stopFillWait) {

	public GttProperties {
		if (stopLimitPercent.compareTo(new BigDecimal("0.1")) < 0 || stopLimitPercent.compareTo(new BigDecimal("5")) > 0) {
			throw new IllegalArgumentException("app.trading.gtt.stop-limit-percent must be 0.1 to 5");
		}
		if (checkEvery.compareTo(Duration.ofSeconds(1)) < 0 || checkEvery.compareTo(Duration.ofMinutes(5)) > 0) {
			throw new IllegalArgumentException("app.trading.gtt.check-every must be 1 s to 5 min");
		}
		if (stopFillWait.compareTo(Duration.ofSeconds(5)) < 0 || stopFillWait.compareTo(Duration.ofMinutes(5)) > 0) {
			throw new IllegalArgumentException("app.trading.gtt.stop-fill-wait must be 5 s to 5 min");
		}
	}

	public static GttProperties defaults() {
		return new GttProperties(BigDecimal.ONE, Duration.ofSeconds(5), Duration.ofSeconds(30));
	}
}
