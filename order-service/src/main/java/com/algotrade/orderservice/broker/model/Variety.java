package com.algotrade.orderservice.broker.model;

/**
 * How an order travels to the exchange (Kite: the {@code :variety} in {@code /orders/:variety}).
 * <ul>
 *   <li>REGULAR: an ordinary order, during market hours</li>
 *   <li>AMO: an after-market order, queued until the next session opens</li>
 *   <li>ICEBERG: a large order shown to the market in 2-50 smaller legs</li>
 *   <li>GTT: not an order but a trigger kept at the broker (up to a year); when the price reaches it,
 *       the broker places a regular limit order. Only a plan's entry uses it ({@link GttOrders})</li>
 * </ul>
 */
public enum Variety {
	REGULAR, AMO, ICEBERG, GTT
}
