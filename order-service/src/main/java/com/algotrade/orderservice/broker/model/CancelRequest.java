package com.algotrade.orderservice.broker.model;

/**
 * A request to cancel an order at the broker.
 *
 * @param variety     how the order was placed (Kite cancels under /orders/:variety)
 * @param brokerStatus the broker's last status word for it, e.g. AMO REQ RECEIVED; may be null
 */
public record CancelRequest(long userId, String brokerOrderId, Variety variety, String brokerStatus) {}
