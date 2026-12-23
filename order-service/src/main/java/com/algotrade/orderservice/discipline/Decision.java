package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.util.List;

/**
 * The engine's verdict. Approved only when every check passed. {@code quantity}: the one asked for,
 * or the largest every limit allows when none was asked for (0 when it could not be sized).
 * {@code entryPrice}: the limit price, or the current price for a market entry (null if unknown).
 */
public record Decision(boolean approved, int quantity, BigDecimal entryPrice, BigDecimal riskAmount,
		List<Check> checks, BigDecimal multiplier) {

	/** A decision on units of 1 (shares, NSE and BSE derivatives). */
	public Decision(boolean approved, int quantity, BigDecimal entryPrice, BigDecimal riskAmount, List<Check> checks) {
		this(approved, quantity, entryPrice, riskAmount, checks, BigDecimal.ONE);
	}

	/** {@code multiplier}: exchange units per quantity (see {@link Contract}); never null. */
	public Decision {
		multiplier = multiplier == null ? BigDecimal.ONE : multiplier;
	}

	public List<Check> failures() {
		return checks.stream().filter(c -> !c.passed()).toList();
	}
}
