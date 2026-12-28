package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One option of a strategy, as the engine judges it.
 *
 * @param quantity units to buy or sell
 * @param lot      units in a lot
 * @param price    the limit its entry goes out with: the worst it is bought or sold at; null without a price
 * @param quote    its last price; null: none known
 * @param listing  what the broker's instrument list says about it; null for paper, which has none
 */
public record StrategyLeg(String instrument, Side side, boolean call, BigDecimal strike, LocalDate expiry, int quantity,
		int lot, BigDecimal price, Quote quote, Listing listing, Contract contract) {

	/** Units of the underlying it is on: negative when sold. */
	BigDecimal signedUnits() {
		BigDecimal units = BigDecimal.valueOf(quantity).multiply(contract.units());
		return side == Side.LONG ? units : units.negate();
	}

	/** What it makes a unit when the underlying ends at {@code settle}, before its price. */
	BigDecimal worthAt(BigDecimal settle) {
		return (call ? settle.subtract(strike) : strike.subtract(settle)).max(BigDecimal.ZERO);
	}
}
