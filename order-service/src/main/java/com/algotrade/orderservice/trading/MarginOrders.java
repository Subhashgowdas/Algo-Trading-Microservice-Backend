package com.algotrade.orderservice.trading;

import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.discipline.PlanRequest;

/** A plan's entry as a broker prices it for margin. */
public final class MarginOrders {

	private MarginOrders() {}

	/** @param plan its choices resolved ({@link PlanService#resolve}) */
	public static MarginOrder entry(PlanRequest plan, int quantity) {
		return new MarginOrder(plan.instrument(), OrderSide.entering(plan.side()), OrderType.of(plan.entryType()),
				plan.choices().product(), quantity, plan.entryPrice(), plan.entryTrigger());
	}
}
