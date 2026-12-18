package com.algotrade.orderservice.trading;

/** MARKET: at the current price. LIMIT: at the price or better. SL_M: a market order once the trigger is crossed. */
public enum OrderType {
	MARKET, LIMIT, SL_M
}
