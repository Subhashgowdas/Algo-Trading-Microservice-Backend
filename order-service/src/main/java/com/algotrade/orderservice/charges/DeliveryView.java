package com.algotrade.orderservice.charges;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;

import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.InstrumentSnapshot;

/**
 * Shares a stock future or option brought into the demat, or took out of it, when it expired. AlgoTrade
 * manages no position in them: the plan ended with the contract, and what the demat holds now is in the
 * broker's holdings. On paper the plan was settled in money, so there these are what live would have delivered.
 *
 * @param received true: bought into the demat; false: given out of it
 * @param shares   how many
 * @param price    paid or got for each: an option's strike, a future's settlement price (a premium is in the plan's result)
 * @param value    shares x price
 */
public record DeliveryView(long planId, String brokerCode, String contract, String underlying, LocalDate expiry,
		boolean received, BigDecimal shares, BigDecimal price, BigDecimal value, Instant settledAt) {

	static DeliveryView of(ExpirySettlement s) {
		boolean received = (s.getSide() == Side.LONG) != InstrumentSnapshot.PUT.equals(s.getInstrumentType());
		BigDecimal shares = BigDecimal.valueOf(s.getQuantity()).multiply(s.getMultiplier());
		BigDecimal price = s.getStrike() != null ? s.getStrike() : s.getSettlePrice();
		return new DeliveryView(s.getPlanId(), s.getBrokerCode(), s.getInstrument(), s.getUnderlying(), s.getExpiry(), received,
				shares, price, shares.multiply(price).setScale(2, RoundingMode.HALF_UP), s.getSettledAt());
	}
}
