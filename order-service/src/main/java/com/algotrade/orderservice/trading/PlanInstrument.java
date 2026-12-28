package com.algotrade.orderservice.trading;

import java.math.BigDecimal;

/**
 * What a plan trades, as its broker's list gives it now.
 *
 * @param name     EXCHANGE:SYMBOL
 * @param snapshot a future's or option's details; null for shares
 * @param sector   the company's sector, or what a contract without one is on (NIFTY); null when nothing says
 */
public record PlanInstrument(String name, InstrumentSnapshot snapshot, String sector) {

	/** No instrument: only the account is looked at. */
	public static final PlanInstrument NONE = new PlanInstrument(null, null, null);

	/** An option's strike; null for shares and futures. */
	BigDecimal strike() {
		return snapshot == null ? null : snapshot.strike();
	}
}
