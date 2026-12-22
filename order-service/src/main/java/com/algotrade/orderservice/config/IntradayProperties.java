package com.algotrade.orderservice.config;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code app.trading.intraday.*}: when the broker squares intraday (MIS) positions off, per exchange,
 * and how long before that AlgoTrade closes them itself and stops new entries.
 * <p>
 * Defaults are Zerodha's times as its bulletin gave them on 21 December 2026: equity 15:25,
 * equity and index derivatives 15:26, commodities 10 minutes before the close. Zerodha may move
 * them on volatile days; set them here when it does. MCX closes at 23:30 or 23:55 by the season;
 * its square-off default is 23:30 (set by the owner on 22 December 2026), so AlgoTrade closes MCX
 * intraday positions at 23:20. Currency (CDS, BCD): 16:45.
 *
 * @param squareOff   exchange (NSE, BSE, NFO, BFO, MCX, CDS, BCD) to the broker's square-off time
 * @param exitBefore  AlgoTrade closes the position this long before the square-off
 * @param entriesStop new intraday entries stop this long before AlgoTrade's exit
 */
@ConfigurationProperties("app.trading.intraday")
public record IntradayProperties(
		Map<String, LocalTime> squareOff,
		@DefaultValue("10m") Duration exitBefore,
		@DefaultValue("15m") Duration entriesStop) {

	public static final Map<String, LocalTime> ZERODHA = Map.of(
			"NSE", LocalTime.of(15, 25), "BSE", LocalTime.of(15, 25),
			"NFO", LocalTime.of(15, 26), "BFO", LocalTime.of(15, 26),
			"CDS", LocalTime.of(16, 45), "BCD", LocalTime.of(16, 45),
			"MCX", LocalTime.of(23, 30));

	public IntradayProperties {
		squareOff = squareOff == null || squareOff.isEmpty() ? ZERODHA : Map.copyOf(squareOff);
		if (exitBefore.isNegative() || exitBefore.compareTo(Duration.ofMinutes(60)) > 0) {
			throw new IllegalArgumentException("app.trading.intraday.exit-before must be 0 to 60 minutes");
		}
		if (entriesStop.isNegative() || entriesStop.compareTo(Duration.ofHours(3)) > 0) {
			throw new IllegalArgumentException("app.trading.intraday.entries-stop must be 0 to 3 hours");
		}
	}
}
