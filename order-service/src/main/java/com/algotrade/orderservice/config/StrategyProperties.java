package com.algotrade.orderservice.config;

import java.math.BigDecimal;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.strategies.*}: option strategies, whose legs are opened, watched and closed as one. (How often
 * they are looked at is {@code check-every}, read by the job itself.)
 *
 * @param entryLimitPercent how far beyond its last price a leg's entry may fill, in percent (0.1 to 10): stock options
 *                          take no market order, and the risk is counted at this limit
 * @param fillWait          every leg must have filled this long after the strategy was sent, or it is closed again
 * @param retryAfter        how long after a leg's exit failed it is tried again (longer each time)
 * @param unwatchedAfter    a price older than this is not watched on, and past it the trader is told
 */
@ConfigurationProperties("app.trading.strategies")
public record StrategyProperties(@DefaultValue("2") BigDecimal entryLimitPercent,
		@DefaultValue("30s") Duration fillWait, @DefaultValue("1m") Duration retryAfter,
		@DefaultValue("1m") Duration unwatchedAfter) {

	private static final Duration LEAST = Duration.ofSeconds(5);
	private static final Duration MOST = Duration.ofMinutes(10);

	public StrategyProperties {
		if (entryLimitPercent.compareTo(new BigDecimal("0.1")) < 0 || entryLimitPercent.compareTo(BigDecimal.TEN) > 0) {
			throw new IllegalArgumentException("app.trading.strategies.entry-limit-percent must be 0.1 to 10");
		}
		require("fill-wait", fillWait);
		require("retry-after", retryAfter);
		require("unwatched-after", unwatchedAfter);
	}

	private static void require(String name, Duration value) {
		if (value.compareTo(LEAST) < 0 || value.compareTo(MOST) > 0) {
			throw new IllegalArgumentException("app.trading.strategies." + name + " must be 5 s to 10 min");
		}
	}

	public static StrategyProperties defaults() {
		return new StrategyProperties(new BigDecimal("2"), Duration.ofSeconds(30), Duration.ofMinutes(1),
				Duration.ofMinutes(1));
	}
}
