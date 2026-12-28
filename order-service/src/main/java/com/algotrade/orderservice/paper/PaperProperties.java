package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.paper}: the money a new paper account starts with, the brokers whose live feeds price
 * paper trades (comma-separated, asked in that order with each trader's own login; none set: typed
 * prices only), and when paper squares intraday positions off while none of them is switched
 * on here (else the broker's own times apply). Charges and contract sizes are
 * those of the one the trader is logged in to ({@link PaperMarket}).
 */
@ConfigurationProperties("app.paper")
public record PaperProperties(@DefaultValue("1000000") BigDecimal startingCapital, String priceFeed,
		Map<String, LocalTime> squareOff) {

	public PaperProperties {
		squareOff = squareOff == null ? Map.of() : Map.copyOf(squareOff);
	}

	/** The feed brokers' codes in order, upper-cased; paper itself cannot be one. */
	public List<String> feedCodes() {
		return priceFeed == null ? List.of() : Arrays.stream(priceFeed.split(","))
				.map(code -> code.trim().toUpperCase(Locale.ROOT))
				.filter(code -> !code.isEmpty() && !PaperExchange.CODE.equals(code)).distinct().toList();
	}

	/** The first feed broker's code; null when none is set. */
	public String feedCode() {
		return feedCodes().stream().findFirst().orElse(null);
	}
}
