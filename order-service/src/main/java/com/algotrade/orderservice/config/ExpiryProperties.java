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
 *              day; an exchange left out keeps its default (NFO, BFO 15:30; CDS, BCD 12:30; MCX 23:55)
 * @param stockClose the same for contracts settled in shares, which trade on through the closing auction;
 *              an exchange left out keeps its default (NFO, BFO 15:45), any other uses {@code close}
 */
@ConfigurationProperties("app.trading.expiry")
public record ExpiryProperties(Map<String, LocalTime> close, Map<String, LocalTime> stockClose) {

	private static final LocalTime NSE_CLOSE = LocalTime.of(15, 30);

	static final Map<String, LocalTime> DEFAULT_CLOSE = Map.of("NFO", NSE_CLOSE, "BFO", NSE_CLOSE, "CDS",
			LocalTime.of(12, 30), "BCD", LocalTime.of(12, 30), "MCX", LocalTime.of(23, 55));
	static final Map<String, LocalTime> DEFAULT_STOCK_CLOSE = Map.of("NFO", LocalTime.of(15, 45), "BFO",
			LocalTime.of(15, 45));

	public ExpiryProperties {
		close = over(DEFAULT_CLOSE, close);
		stockClose = over(DEFAULT_STOCK_CLOSE, stockClose);
	}

	private static Map<String, LocalTime> over(Map<String, LocalTime> defaults, Map<String, LocalTime> set) {
		Map<String, LocalTime> all = new HashMap<>(defaults);
		if (set != null) {
			all.putAll(set);
		}
		return Map.copyOf(all);
	}

	/** When a contract of {@code exchange} stops trading on its expiry day; {@code physical}: it settles in shares. */
	public LocalTime closeOf(String exchange, boolean physical) {
		LocalTime usual = close.getOrDefault(exchange, NSE_CLOSE);
		return physical ? stockClose.getOrDefault(exchange, usual) : usual;
	}

	/** The defaults: every exchange's close as above. */
	public static ExpiryProperties defaults() {
		return new ExpiryProperties(null, null);
	}
}
