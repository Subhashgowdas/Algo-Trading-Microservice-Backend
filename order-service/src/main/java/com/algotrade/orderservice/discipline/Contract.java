package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * What the broker's contract means for a plan's money and size.
 *
 * @param multiplier     exchange units per quantity (MCX CRUDEOIL 100); 1 for shares, NSE and BSE
 *                       derivatives. Every rupee figure (risk, value, P&amp;L, charges) is price x quantity x this
 * @param freezeQuantity the most one order may hold; null: no limit kept
 * @param freezeOf       what the limit is of, for messages (e.g. "NIFTY on NFO")
 * @param problem        why the multiplier is not known (then the plan cannot be decided); null: it is
 */
public record Contract(BigDecimal multiplier, Integer freezeQuantity, String freezeOf, String problem) {

	/** Shares and NSE/BSE derivatives with no freeze limit kept. */
	public static final Contract PLAIN = new Contract(BigDecimal.ONE, null, null, null);

	/** The multiplier to compute with: 1 while unknown (the plan fails MULTIPLIER then). */
	public BigDecimal units() {
		return problem != null || multiplier == null ? BigDecimal.ONE : multiplier;
	}
}
