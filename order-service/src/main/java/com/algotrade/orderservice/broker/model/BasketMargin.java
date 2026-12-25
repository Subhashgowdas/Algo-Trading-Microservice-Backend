package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * The margin a basket needs, priced together.
 *
 * @param separate the orders' margins added up, as if placed one at a time
 * @param combined what the broker blocks for them together (lower when they hedge each other)
 * @param each     each order's own margin, in the basket's order
 */
public record BasketMargin(BigDecimal separate, BigDecimal combined, List<BigDecimal> each) {

	/** What placing them together saves (never negative). */
	public BigDecimal benefit() {
		BigDecimal saved = separate.subtract(combined);
		return saved.signum() > 0 ? saved : BigDecimal.ZERO;
	}
}
