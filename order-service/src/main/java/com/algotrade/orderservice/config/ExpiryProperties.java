package com.algotrade.orderservice.config;

import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code app.trading.expiry.*}: when futures and options stop trading on their expiry day. They are
 * settled on the verified close of that day, which is read once the day is over.
 *
 * @param close exchange (NFO, BFO, MCX, CDS, BCD) to the time its contracts stop trading on their expiry
 *              day; an exchange left out keeps its default (NFO, BFO 15:30; CDS, BCD 12:30; MCX 23:30)
 */
@ConfigurationProperties("app.trading.expiry")
public record ExpiryProperties(Map<String, LocalTime> close) {

	static final Map<String, LocalTime> DEFAULT_CLOSE = Map.of("NFO", LocalTime.of(15, 30), "BFO", LocalTime.of(15, 30),
			"CDS", LocalTime.of(12, 30), "BCD", LocalTime.of(12, 30), "MCX", LocalTime.of(23, 30));

	public ExpiryProperties {
		Map<String, LocalTime> all = new HashMap<>(DEFAULT_CLOSE);
		if (close != null) {
			all.putAll(close);
		}
		close = Map.copyOf(all);
	}

	/** The defaults: every exchange's close as above. */
	public static ExpiryProperties defaults() {
		return new ExpiryProperties(null);
	}
}
