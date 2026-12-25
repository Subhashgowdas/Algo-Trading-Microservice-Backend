package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * The engine's verdict. Approved only when every check passed. {@code quantity}: the one asked for,
 * or the largest every limit allows when none was asked for (0 when it could not be sized).
 * {@code entryPrice}: the limit price, or the current price for a market entry (null if unknown).
 * {@code blockedAmount}: what the entry sets aside from the free funds (the broker's margin, or the full
 * value; see {@link Margin}).
 */
public record Decision(boolean approved, int quantity, BigDecimal entryPrice, BigDecimal riskAmount,
		List<Check> checks, BigDecimal multiplier, BigDecimal blockedAmount) {

	/** A decision on units of 1 (shares, NSE and BSE derivatives) that sets aside its full value. */
	public Decision(boolean approved, int quantity, BigDecimal entryPrice, BigDecimal riskAmount, List<Check> checks) {
		this(approved, quantity, entryPrice, riskAmount, checks, BigDecimal.ONE);
	}

	/** A decision that sets aside its full value. */
	public Decision(boolean approved, int quantity, BigDecimal entryPrice, BigDecimal riskAmount, List<Check> checks,
			BigDecimal multiplier) {
		this(approved, quantity, entryPrice, riskAmount, checks, multiplier, fullValue(entryPrice, quantity, multiplier));
	}

	/** {@code multiplier}: exchange units per quantity (see {@link Contract}); never null. */
	public Decision {
		multiplier = multiplier == null ? BigDecimal.ONE : multiplier;
		blockedAmount = blockedAmount == null ? BigDecimal.ZERO : blockedAmount;
	}

	private static BigDecimal fullValue(BigDecimal entryPrice, int quantity, BigDecimal multiplier) {
		return entryPrice == null ? BigDecimal.ZERO
				: entryPrice.multiply(BigDecimal.valueOf(quantity)).multiply(multiplier == null ? BigDecimal.ONE : multiplier)
						.setScale(2, RoundingMode.HALF_UP);
	}

	public List<Check> failures() {
		return checks.stream().filter(c -> !c.passed()).toList();
	}
}
