package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;
import java.util.List;

import com.algotrade.orderservice.trading.OrderSide;

/**
 * A GTT to place or change: one leg (a single trigger) or two (OCO: when one fires, the other
 * stops). Legs are in rising order of trigger, as the broker wants them; each places a limit order.
 *
 * @param lastPrice the instrument's last price, which the broker asks for with the trigger
 */
public record GttRequest(long userId, String instrument, BigDecimal lastPrice, List<Leg> legs) {

	/** One trigger and the limit order it places. */
	public record Leg(BigDecimal trigger, OrderSide side, int quantity, Product product, BigDecimal limit) {}

	public GttRequest {
		legs = List.copyOf(legs);
		if (legs.isEmpty() || legs.size() > 2) {
			throw new IllegalArgumentException("a GTT has one or two legs");
		}
		if (legs.size() == 2 && legs.get(0).trigger().compareTo(legs.get(1).trigger()) >= 0) {
			throw new IllegalArgumentException("the legs of a two-leg GTT are in rising order of trigger");
		}
	}

	public boolean twoLeg() {
		return legs.size() == 2;
	}
}
