package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A day's MTF interest, or a pledge charge, on a plan; {@code total} null: not recorded. */
public record HoldingCostView(HoldingCost.Kind kind, LocalDate day, BigDecimal borrowed, BigDecimal amount,
		BigDecimal gst, BigDecimal total, String ratesBroker, String rateIds) {

	public static HoldingCostView of(HoldingCost c) {
		return new HoldingCostView(c.getKind(), c.getDay(), c.getBorrowed(), c.getAmount(), c.getGst(), c.getTotal(),
				c.getRatesBroker(), c.getRateIds());
	}
}
