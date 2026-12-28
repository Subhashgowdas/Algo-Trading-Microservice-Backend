package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * What the broker blocks for a plan's entry, for the funds check and for sizing by available margin.
 *
 * @param perUnit what one unit of quantity needs (the broker's margin for the order divided by its quantity);
 *                null: the full value (entry x multiplier)
 * @param note    whose margin it is ("Zerodha's margin"), or why the full value is counted; may be null
 * @param known   false when neither is right (an option sold needs the broker's margin): the funds check fails
 */
public record Margin(BigDecimal perUnit, String note, boolean known) {

	/** The full value, nothing else known: what shares bought for delivery or an option bought need anyway. */
	public static final Margin FULL_VALUE = new Margin(null, null, true);

	public Margin {
		if (perUnit != null && perUnit.signum() < 0) {
			throw new IllegalArgumentException("A margin is never negative");
		}
	}

	/** The broker's own figure, per unit of quantity. */
	public static Margin of(BigDecimal perUnit, String source) {
		return new Margin(perUnit, source, true);
	}

	/** The broker's margin is not known; the full value is counted, and {@code why} says so. */
	public static Margin fullValue(String why) {
		return new Margin(null, why, true);
	}

	/** The broker's margin is not known and the full value would understate it: nothing can be decided on funds. */
	public static Margin unknown(String why) {
		return new Margin(null, why, false);
	}

	/** What one unit needs, given what one unit is worth. */
	BigDecimal perUnit(BigDecimal valuePerUnit) {
		return perUnit != null ? perUnit : valuePerUnit;
	}
}
