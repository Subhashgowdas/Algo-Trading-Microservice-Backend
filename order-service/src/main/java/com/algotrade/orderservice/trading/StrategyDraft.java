package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.util.List;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.PlanRequest;

/** A strategy as it will be placed once the engine approves it. */
record StrategyDraft(String brokerCode, String name, String underlying, Product product, BigDecimal stopLoss,
		BigDecimal target, List<Leg> legs) {

	/**
	 * One leg: a plan with a limit entry and no stop or target of its own.
	 *
	 * @param ownMargin what it would need alone: its share of the strategy's margin follows it
	 */
	record Leg(PlanRequest request, PlanFacts facts, BigDecimal units, BigDecimal ownMargin) {}
}
