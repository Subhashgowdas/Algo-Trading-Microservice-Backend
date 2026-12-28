package com.algotrade.orderservice.trading;

import com.algotrade.orderservice.discipline.EntryType;

/**
 * MARKET: at the current price. LIMIT: at the price or better. SL: a limit order sent once the
 * trigger is crossed (needs a price and a trigger). SL_M: a market order once the trigger is crossed.
 */
public enum OrderType {
	MARKET, LIMIT, SL, SL_M;

	/** The order an entry of {@code type} is sent as. */
	public static OrderType of(EntryType type) {
		return valueOf(type.name());
	}
}
