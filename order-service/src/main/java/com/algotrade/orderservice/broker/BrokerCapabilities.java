package com.algotrade.orderservice.broker;

import java.util.Set;

import com.algotrade.orderservice.trading.OrderType;

/**
 * What a broker can do. The ticket and the risk checks read this, so nobody is offered what the
 * broker cannot do (varieties, products, GTT and baskets join as live adapters arrive).
 *
 * @param orderTypes order types the broker accepts
 * @param simulated  true for the paper broker: no real money moves
 */
public record BrokerCapabilities(Set<OrderType> orderTypes, boolean simulated) {}
