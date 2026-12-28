package com.algotrade.orderservice.trading;

import com.algotrade.orderservice.discipline.Side;

public enum OrderSide {
	BUY, SELL;

	/** The side that opens a position. */
	public static OrderSide entering(Side side) {
		return side == Side.LONG ? BUY : SELL;
	}

	public OrderSide opposite() {
		return this == BUY ? SELL : BUY;
	}
}
