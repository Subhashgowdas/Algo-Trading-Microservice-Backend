package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * What the trader already has in the plan's instrument, on the plan's side, at its broker: open positions and
 * entries still waiting. An order that adds to it (averaging, or building up in steps) makes it larger, not a
 * second position: the limits of one position count both together, so adding never gets around them.
 *
 * @param quantity how much is held
 * @param value    at the prices it was bought or sold at, multiplier included
 * @param margin   what it sets aside
 * @param risk     what it loses at its stop-losses
 */
public record HeldPosition(int quantity, BigDecimal value, BigDecimal margin, BigDecimal risk) {

	public static final HeldPosition NONE = new HeldPosition(0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

	public boolean any() {
		return quantity > 0;
	}

	public HeldPosition plus(HeldPosition more) {
		return new HeldPosition(quantity + more.quantity, value.add(more.value), margin.add(more.margin),
				risk.add(more.risk));
	}

	/**
	 * The average price once {@code more} is added at {@code price}.
	 *
	 * @param units exchange units in one quantity
	 */
	BigDecimal averageWith(int more, BigDecimal price, BigDecimal units) {
		BigDecimal all = BigDecimal.valueOf((long) quantity + more).multiply(units);
		return value.add(price.multiply(BigDecimal.valueOf(more)).multiply(units)).divide(all, 2, RoundingMode.HALF_UP);
	}
}
