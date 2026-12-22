package com.algotrade.orderservice.trading;

/**
 * MARKET: at the current price. LIMIT: at the price or better. SL: a limit order sent once the
 * trigger is crossed (needs a price and a trigger). SL_M: a market order once the trigger is crossed.
 */
public enum OrderType {
	MARKET, LIMIT, SL, SL_M
}
