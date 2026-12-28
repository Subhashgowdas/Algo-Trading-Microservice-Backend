package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

import com.algotrade.orderservice.trading.OrderType;

/**
 * A request to change an open order's prices at the broker. Type and quantity are sent as they
 * are (Kite wants them with every change); only the price and the trigger change.
 *
 * @param variety      how the order was placed (Kite changes it under /orders/:variety)
 * @param brokerStatus the broker's last status word for it, e.g. AMO REQ RECEIVED; may be null
 * @param limitPrice   the new price (LIMIT, SL); null for MARKET and SL_M
 * @param triggerPrice the new trigger (SL, SL_M); null otherwise
 */
public record ModifyRequest(long userId, String brokerOrderId, Variety variety, String brokerStatus, OrderType type,
		int quantity, BigDecimal limitPrice, BigDecimal triggerPrice) {}
