package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;

/**
 * Shares in the demat account (or bought, awaiting delivery: {@code t1Quantity}).
 *
 * @param dayChangePercent today's move of the price, in percent, may be null
 */
public record BrokerHolding(String instrument, int quantity, int t1Quantity, BigDecimal averagePrice,
		BigDecimal lastPrice, BigDecimal pnl, BigDecimal dayChangePercent) {}
