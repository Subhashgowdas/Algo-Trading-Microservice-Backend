package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

/**
 * The price an expired contract settles at: the close of its settlement spot on its expiry day.
 *
 * @param spot     the instrument whose close it is (NSE:NIFTY 50, NSE:INFY); null when the trader typed it
 * @param price    that close
 * @param verified the exchange's own close for a finished day, read from the broker; false when typed
 * @param source   where it came from (Kite's day close of NSE:NIFTY 50 on 2026-12-29, typed by the trader)
 */
public record SettlementPrice(String spot, BigDecimal price, boolean verified, String source) {

	/** A price the trader typed from the exchange's settlement figures. */
	public static SettlementPrice typed(BigDecimal price) {
		return new SettlementPrice(null, price, false, "typed by the trader");
	}
}
