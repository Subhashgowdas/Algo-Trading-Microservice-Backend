package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.config.ExpiryProperties;
import com.algotrade.orderservice.config.TradingProperties;
import com.algotrade.orderservice.instruments.Exchange;

/**
 * When a plan's contract stops trading: its expiry day, at its exchange's close. After that nothing is
 * sent for it any more, since the broker would refuse it, and it waits to be settled.
 */
@Component
public class ExpiryHours {

	private final ExpiryProperties properties;
	private final ZoneId zone;

	public ExpiryHours(ExpiryProperties properties, TradingProperties trading) {
		this.properties = properties;
		this.zone = trading.zone();
	}

	/** When the plan's contract stops trading; empty for shares. */
	public Optional<Instant> stopsTrading(TradePlan plan) {
		return plan.snapshot().map(s -> stopsTrading(plan.getInstrument(), s));
	}

	/** When the contract {@code instrument}, as snapshotted, stops trading. */
	public Instant stopsTrading(String instrument, InstrumentSnapshot snapshot) {
		return snapshot.expiry().atTime(close(instrument, snapshot.physical())).atZone(zone).toInstant();
	}

	/** Whether the plan's contract has stopped trading by {@code now}. */
	public boolean stopped(TradePlan plan, Instant now) {
		return stopsTrading(plan).map(at -> !now.isBefore(at)).orElse(false);
	}

	/** A contract that has stopped trading takes no new plan: 409 CONTRACT_EXPIRED. */
	void requireTrading(PlanInstrument on, Instant now) {
		if (on.snapshot() != null && !now.isBefore(stopsTrading(on.name(), on.snapshot()))) {
			throw new TradingException(TradingError.CONTRACT_EXPIRED, on.name() + " expired on " + on.snapshot().expiry()
					+ ": it takes no new plan.");
		}
	}

	private LocalTime close(String instrument, boolean physical) {
		return properties.closeOf(Exchange.ofInstrument(instrument).map(Enum::name).orElse(""), physical);
	}
}
