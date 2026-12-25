package com.algotrade.orderservice.broker.model;

import com.algotrade.orderservice.trading.OrderSide;

/**
 * Moves an open position from one product to another (MIS to CNC or NRML, and back), without
 * trading: the broker re-books it.
 *
 * @param side      BUY for a long position, SELL for a short one (as the broker asks)
 * @param overnight the position was carried from an earlier day (Zerodha: position_type overnight)
 */
public record ConvertRequest(long userId, String instrument, OrderSide side, int quantity, Product from, Product to,
		boolean overnight) {

	public ConvertRequest {
		if (quantity < 1 || from == to) {
			throw new IllegalArgumentException("a conversion needs a quantity and two different products");
		}
	}
}
