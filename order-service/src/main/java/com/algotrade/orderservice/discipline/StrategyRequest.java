package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.util.List;

import com.algotrade.orderservice.broker.model.Product;

/**
 * Several options on one underlying, to be opened and closed as one.
 *
 * @param stopLoss the combined loss that closes every leg; null: none
 * @param target   the combined profit that closes every leg; null: none
 */
public record StrategyRequest(String underlying, List<StrategyLeg> legs, Product product, BigDecimal stopLoss,
		BigDecimal target) {

	public StrategyRequest {
		legs = List.copyOf(legs);
	}

	/** The full contract value of its legs added up: each leg is exposure of its own, bought or sold. */
	BigDecimal contractValue() {
		return legs.stream().map(leg -> leg.strike().multiply(leg.signedUnits().abs())).reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/** The premium paid for the options it buys. */
	BigDecimal premiumPaid() {
		return legs.stream().filter(leg -> leg.side() == Side.LONG && leg.price() != null)
				.map(leg -> leg.price().multiply(leg.signedUnits())).reduce(BigDecimal.ZERO, BigDecimal::add);
	}
}
