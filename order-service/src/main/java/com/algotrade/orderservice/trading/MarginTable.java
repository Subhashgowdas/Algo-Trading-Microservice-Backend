package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.util.List;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Side;

/**
 * What a quantity of an instrument needs in each product it can be traded in.
 *
 * @param value           quantity x price x multiplier
 * @param availableMargin what a new position may still use (the capital limit less the margin in use)
 */
public record MarginTable(String brokerCode, String instrument, Side side, int quantity, int lotSize,
		BigDecimal multiplier, BigDecimal price, BigDecimal value, BigDecimal availableMargin,
		List<ProductMargin> products) {

	/**
	 * @param margin         what the quantity sets aside; null when the broker's margin is needed and not known
	 * @param leverage       value for each rupee set aside (5 = 5x); null without a margin
	 * @param maxQuantity    the most the money limits allow, in whole lots; a stop may allow less
	 * @param limit          the limit that stops it there
	 * @param borrowed       what the broker funds (MTF); null for the other products
	 * @param interestPerDay the interest on it for a day; null when none is charged or no rate is kept
	 * @param note           whose margin it is, or why the full value is counted; may be null
	 */
	public record ProductMargin(Product product, BigDecimal margin, BigDecimal leverage, int maxQuantity, String limit,
			BigDecimal borrowed, BigDecimal interestPerDay, String note) {}
}
