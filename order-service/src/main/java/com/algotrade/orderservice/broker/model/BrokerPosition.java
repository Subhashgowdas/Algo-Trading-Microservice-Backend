package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

/**
 * A position as the broker holds it (Zerodha: the "net" positions), whoever placed its orders.
 *
 * @param quantity  net: positive long, negative short, 0 closed today
 * @param overnight part of it was carried from an earlier day
 * @param pnl       the broker's profit or loss on it (realised and open), may be null
 */
public record BrokerPosition(String instrument, Product product, int quantity, BigDecimal averagePrice,
		BigDecimal lastPrice, BigDecimal pnl, boolean overnight, BigDecimal multiplier) {

	/** {@code multiplier}: units per quantity as the broker counts the position (Kite's multiplier); 1 if not given. */
	public BrokerPosition {
		multiplier = multiplier == null ? BigDecimal.ONE : multiplier;
	}

	public BrokerPosition(String instrument, Product product, int quantity, BigDecimal averagePrice, BigDecimal lastPrice,
			BigDecimal pnl, boolean overnight) {
		this(instrument, product, quantity, averagePrice, lastPrice, pnl, overnight, BigDecimal.ONE);
	}
}
