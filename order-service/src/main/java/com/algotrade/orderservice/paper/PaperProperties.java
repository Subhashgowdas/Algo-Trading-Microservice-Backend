package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.Locale;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.paper}: the money a new paper account starts with, the broker whose live feed prices
 * paper trades (each trader's own login to it; none set: typed prices only), and when paper squares
 * intraday positions off while that broker is not switched on here (with it on, its times apply).
 */
@ConfigurationProperties("app.paper")
public record PaperProperties(@DefaultValue("1000000") BigDecimal startingCapital, String priceFeed,
		Map<String, LocalTime> squareOff) {

	public PaperProperties {
		squareOff = squareOff == null ? Map.of() : Map.copyOf(squareOff);
	}

	/** The feed broker's code, upper-cased; null when none is set. */
	public String feedCode() {
		return priceFeed == null || priceFeed.isBlank() ? null : priceFeed.trim().toUpperCase(Locale.ROOT);
	}
}
