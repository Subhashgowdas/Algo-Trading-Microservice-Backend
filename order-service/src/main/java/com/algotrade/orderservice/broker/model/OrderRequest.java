package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/**
 * The canonical order the order manager hands an adapter. Prices are BigDecimal, never double.
 *
 * @param tag     our order's id at the broker, for lookups after a timeout or a crash
 * @param options variety, product, validity and the extras
 */
public record OrderRequest(long userId, String tag, String instrument, OrderSide side, OrderType type, int quantity,
		BigDecimal limitPrice, BigDecimal triggerPrice, OrderOptions options) {

	public OrderRequest {
		if (options == null) {
			throw new IllegalArgumentException("An order needs its options");
		}
	}

	/** A regular CNC order valid for the day (tests and simple callers). */
	public OrderRequest(long userId, String tag, String instrument, OrderSide side, OrderType type, int quantity,
			BigDecimal limitPrice, BigDecimal triggerPrice) {
		this(userId, tag, instrument, side, type, quantity, limitPrice, triggerPrice, OrderOptions.regular(Product.CNC));
	}
}
