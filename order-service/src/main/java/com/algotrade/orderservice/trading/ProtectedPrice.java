package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** The limit of an order that must fill although it cannot go at market: a stop's leg, or an exit. */
final class ProtectedPrice {

	/** The tick used when the instrument's is not known. */
	private static final BigDecimal COMMON_TICK = new BigDecimal("0.05");

	private ProtectedPrice() {}

	/**
	 * A limit {@code percent} worse than {@code price} for {@code side} (a sell lower, a buy higher), rounded
	 * away from the market to the tick, so the order fills in a fast move.
	 */
	static BigDecimal beyond(BigDecimal price, OrderSide side, BigDecimal percent, BigDecimal tick) {
		boolean sell = side == OrderSide.SELL;
		BigDecimal raw = price.multiply(BigDecimal.ONE.add((sell ? percent.negate() : percent).movePointLeft(2)));
		BigDecimal step = tick == null || tick.signum() <= 0 ? COMMON_TICK : tick;
		BigDecimal limit = raw.divide(step, 0, sell ? RoundingMode.FLOOR : RoundingMode.CEILING).multiply(step);
		return limit.signum() > 0 ? limit.stripTrailingZeros() : step;
	}
}
