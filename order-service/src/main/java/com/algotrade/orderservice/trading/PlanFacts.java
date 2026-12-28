package com.algotrade.orderservice.trading;

import java.math.BigDecimal;

/**
 * What was known when a plan was made and is kept on it, so nothing about it depends on a list, a price or a
 * rule that has changed since.
 *
 * @param judgedPrice       the last price it was decided at (a GTT is sent with it), or null
 * @param tickSize          the instrument's tick (a limit beyond a stop is rounded to it), or null
 * @param snapshot          a future's or option's details, from which it is settled at expiry; null for shares
 * @param sector            the company's sector, or the index a contract is on; null when nothing says
 * @param stopWithinSeconds the trader's rule: how soon after the entry fills its stop must be at the broker; null: no limit
 */
public record PlanFacts(BigDecimal judgedPrice, BigDecimal tickSize, InstrumentSnapshot snapshot, String sector,
		Integer stopWithinSeconds) {

	public static final PlanFacts NONE = new PlanFacts(null, null, null, null, null);

	/** Only the price it was judged at and the tick. */
	public static PlanFacts priced(BigDecimal judgedPrice, BigDecimal tickSize) {
		return new PlanFacts(judgedPrice, tickSize, null, null, null);
	}
}
