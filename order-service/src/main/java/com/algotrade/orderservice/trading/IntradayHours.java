package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.BrokerRegistry;
import com.algotrade.orderservice.config.IntradayProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.discipline.Intraday;
import com.algotrade.orderservice.instruments.Exchange;

/**
 * Today's intraday times for an instrument at a broker, from the exchange's square-off: the
 * configured override, else the broker's own; a simulated broker squares off when its feed broker
 * does (when that broker is switched on here), else at its own times.
 */
@Component
public class IntradayHours {

	private final IntradayProperties properties;
	private final BrokerRegistry brokers;
	private final ZoneId zone;

	public IntradayHours(IntradayProperties properties, BrokerRegistry brokers, TradingProperties trading) {
		this.properties = properties;
		this.brokers = brokers;
		this.zone = trading.zone();
	}

	/** Empty for an exchange with no square-off time (then no intraday plan is allowed there). */
	public Optional<Intraday> on(String brokerCode, String instrument, Instant now) {
		int colon = instrument == null ? -1 : instrument.indexOf(':');
		LocalTime squareOff = colon < 0 ? null : squareOff(brokerCode, instrument.substring(0, colon));
		if (squareOff == null) {
			return Optional.empty();
		}
		LocalDate today = now.atZone(zone).toLocalDate();
		Instant brokers = today.atTime(squareOff).atZone(zone).toInstant();
		Instant ours = brokers.minus(properties.exitBefore());
		return Optional.of(new Intraday(ours.minus(properties.entriesStop()), ours, brokers));
	}

	public String describe(String brokerCode) {
		return "AlgoTrade closes intraday (MIS) positions " + properties.exitBefore().toMinutes()
				+ " min before the broker's square-off (equity " + squareOff(brokerCode, Exchange.NSE.name()) + ", F&O "
				+ squareOff(brokerCode, Exchange.NFO.name()) + "), and new intraday entries stop "
				+ properties.entriesStop().toMinutes() + " min before that.";
	}

	private LocalTime squareOff(String brokerCode, String exchange) {
		LocalTime override = properties.squareOff().get(exchange);
		if (override != null) {
			return override;
		}
		Optional<BrokerProfile> profile = brokers.profile(brokerCode);
		Optional<LocalTime> feed = profile.filter(BrokerProfile::simulated)
				.flatMap(p -> brokers.profile(p.pricedAs()))
				.map(p -> p.squareOff().get(exchange));
		return feed.orElseGet(() -> profile.map(p -> p.squareOff().get(exchange)).orElse(null));
	}
}
