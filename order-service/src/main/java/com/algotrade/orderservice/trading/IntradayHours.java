package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.config.IntradayProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.Intraday;

/** Today's intraday times for an instrument, from its exchange's square-off ({@link IntradayProperties}). */
@Component
public class IntradayHours {

	private final IntradayProperties properties;
	private final ZoneId zone;

	public IntradayHours(IntradayProperties properties, TradingProperties trading) {
		this.properties = properties;
		this.zone = trading.zone();
	}

	/** Empty for an exchange with no square-off time set (then no intraday plan is allowed there). */
	public Optional<Intraday> on(String instrument, Instant now) {
		int colon = instrument == null ? -1 : instrument.indexOf(':');
		LocalTime squareOff = colon < 0 ? null : properties.squareOff().get(instrument.substring(0, colon));
		if (squareOff == null) {
			return Optional.empty();
		}
		LocalDate today = now.atZone(zone).toLocalDate();
		Instant brokers = today.atTime(squareOff).atZone(zone).toInstant();
		Instant ours = brokers.minus(properties.exitBefore());
		return Optional.of(new Intraday(ours.minus(properties.entriesStop()), ours, brokers));
	}

	public String describe() {
		return "AlgoTrade closes intraday (MIS) positions " + properties.exitBefore().toMinutes()
				+ " min before the broker's square-off (equity " + properties.squareOff().get("NSE") + ", F&O "
				+ properties.squareOff().get("NFO") + "), and new intraday entries stop "
				+ properties.entriesStop().toMinutes() + " min before that.";
	}
}
