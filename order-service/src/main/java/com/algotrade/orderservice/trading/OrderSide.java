package com.algotrade.orderservice.trading;

public enum OrderSide {
	BUY, SELL;

	public OrderSide opposite() {
		return this == BUY ? SELL : BUY;
	}
}
