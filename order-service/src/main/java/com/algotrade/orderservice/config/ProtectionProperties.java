package com.algotrade.orderservice.config;

import java.math.BigDecimal;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.protection.*}: how a position is closed where the exchange takes no market order.
 * <p>
 * A GTT's orders are limit orders, and some instruments take no SL-M or MARKET order (see
 * {@code BrokerRules#stopType}). Such a stop or exit is a limit order {@code limitPercent} beyond its price, so it
 * fills in a fast move. A gap past even that leaves it unfilled: after {@code fillWait} it is cancelled and the
 * position is closed at the price of then.
 *
 * @param limitPercent  how far beyond the stop (or the last price, for an exit) the limit is, in percent (0.1 to 5)
 * @param gttCheckEvery how often an active GTT is read from the broker
 * @param fillWait      how long such an order may stay unfilled once it is at the exchange
 */
@ConfigurationProperties("app.trading.protection")
public record ProtectionProperties(
		@DefaultValue("1") BigDecimal limitPercent,
		@DefaultValue("5s") Duration gttCheckEvery,
		@DefaultValue("30s") Duration fillWait) {

	public ProtectionProperties {
		if (limitPercent.compareTo(new BigDecimal("0.1")) < 0 || limitPercent.compareTo(new BigDecimal("5")) > 0) {
			throw new IllegalArgumentException("app.trading.protection.limit-percent must be 0.1 to 5");
		}
		if (gttCheckEvery.compareTo(Duration.ofSeconds(1)) < 0 || gttCheckEvery.compareTo(Duration.ofMinutes(5)) > 0) {
			throw new IllegalArgumentException("app.trading.protection.gtt-check-every must be 1 s to 5 min");
		}
		if (fillWait.compareTo(Duration.ofSeconds(5)) < 0 || fillWait.compareTo(Duration.ofMinutes(5)) > 0) {
			throw new IllegalArgumentException("app.trading.protection.fill-wait must be 5 s to 5 min");
		}
	}

	public static ProtectionProperties defaults() {
		return new ProtectionProperties(BigDecimal.ONE, Duration.ofSeconds(5), Duration.ofSeconds(30));
	}
}
