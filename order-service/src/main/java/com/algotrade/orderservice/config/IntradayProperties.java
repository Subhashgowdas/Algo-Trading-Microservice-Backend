package com.algotrade.orderservice.config;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.intraday.*}: how long before the broker's square-off AlgoTrade closes intraday
 * (MIS) positions itself and stops new entries. Each broker's square-off times are in its profile;
 * {@code square-off} overrides them for every broker (a broker moves them on a volatile day).
 *
 * @param squareOff   exchange (NSE, BSE, NFO, BFO, MCX, CDS, BCD) to the square-off time; empty: each
 *                    broker's own
 * @param exitBefore  AlgoTrade closes the position this long before the square-off
 * @param entriesStop new intraday entries stop this long before AlgoTrade's exit
 */
@ConfigurationProperties("app.trading.intraday")
public record IntradayProperties(
		Map<String, LocalTime> squareOff,
		@DefaultValue("10m") Duration exitBefore,
		@DefaultValue("15m") Duration entriesStop) {

	public IntradayProperties {
		squareOff = squareOff == null ? Map.of() : Map.copyOf(squareOff);
		if (exitBefore.isNegative() || exitBefore.compareTo(Duration.ofMinutes(60)) > 0) {
			throw new IllegalArgumentException("app.trading.intraday.exit-before must be 0 to 60 minutes");
		}
		if (entriesStop.isNegative() || entriesStop.compareTo(Duration.ofHours(3)) > 0) {
			throw new IllegalArgumentException("app.trading.intraday.entries-stop must be 0 to 3 hours");
		}
	}
}
