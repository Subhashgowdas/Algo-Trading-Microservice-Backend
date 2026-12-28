package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/**
 * One order of a basket, as the broker prices it for margin.
 *
 * @param price        LIMIT and SL only (null otherwise)
 * @param triggerPrice SL and SL-M only (null otherwise)
 */
public record MarginOrder(String instrument, OrderSide side, OrderType type, Product product, int quantity,
		BigDecimal price, BigDecimal triggerPrice) {}
