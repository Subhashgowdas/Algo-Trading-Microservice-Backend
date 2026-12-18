package com.algotrade.orderservice.broker;

import java.math.BigDecimal;

import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/**
 * The canonical order the order manager hands an adapter. Prices are BigDecimal, never double.
 *
 * @param tag our order's id at the broker, for lookups after a timeout or a crash
 */
public record OrderRequest(long userId, String tag, String instrument, OrderSide side, OrderType type, int quantity,
		BigDecimal limitPrice, BigDecimal triggerPrice) {}
