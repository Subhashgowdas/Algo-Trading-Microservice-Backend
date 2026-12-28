package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.trading.OrderSide;

/**
 * What holding shares bought with margin (MTF) costs, from the broker's rates ({@link Segment#EQ_MTF}):
 * interest a day on the amount borrowed, and the charge for pledging or unpledging one stock.
 */
@Component
public class MtfRates {

	/** One charge and the GST on it. */
	public record Cost(BigDecimal amount, BigDecimal gst, List<Long> rateIds) {

		public BigDecimal total() {
			return amount.add(gst);
		}
	}

	private final ChargeRateBook rates;

	public MtfRates(ChargeRateBook rates) {
		this.rates = rates;
	}

	/** One day's interest on {@code borrowed}; empty when no rate is kept for the broker. */
	public Optional<Cost> interest(String ratesBroker, String exchange, BigDecimal borrowed, Instant at) {
		return cost(ChargeRate.Component.INTEREST, ratesBroker, exchange, borrowed, at);
	}

	/** Pledging one stock, or unpledging it; empty when no rate is kept for the broker. */
	public Optional<Cost> pledge(String ratesBroker, String exchange, Instant at) {
		return cost(ChargeRate.Component.PLEDGE, ratesBroker, exchange, BigDecimal.ZERO, at);
	}

	private Optional<Cost> cost(ChargeRate.Component component, String ratesBroker, String exchange, BigDecimal value,
			Instant at) {
		if (ratesBroker == null) {
			return Optional.empty();
		}
		Map<ChargeRate.Component, ChargeRate> inForce = rates.inForce(ratesBroker, Segment.EQ_MTF, at, OrderSide.BUY, exchange);
		ChargeRate rate = inForce.get(component);
		if (rate == null) {
			return Optional.empty();
		}
		ChargeRate gst = rate.isTaxable() ? inForce.get(ChargeRate.Component.GST) : null;
		BigDecimal amount = ChargesCalculator.amount(rate, value);
		return Optional.of(new Cost(amount,
				gst == null ? BigDecimal.ZERO.setScale(2) : ChargesCalculator.amount(gst, amount),
				Stream.of(rate, gst).filter(Objects::nonNull).map(ChargeRate::getId).filter(Objects::nonNull).toList()));
	}
}
