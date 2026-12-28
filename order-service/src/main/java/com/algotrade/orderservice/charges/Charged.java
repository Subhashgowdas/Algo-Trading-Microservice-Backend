package com.algotrade.orderservice.charges;

import java.math.BigDecimal;

/**
 * A row of what trading cost: a fill ({@link FillCharge}), a correction of one ({@link ChargeAdjustment}),
 * an expiry settlement ({@link ExpirySettlement}), or the cost of holding ({@link HoldingCost}). Reports add them up without asking which it is.
 */
public interface Charged {

	long getUserId();

	String getBrokerCode();

	String getInstrument();

	/** Null when not recorded (no rate covered it): then its items are zeros, not known amounts. */
	BigDecimal getTotal();

	/** MTF interest in the total. */
	default BigDecimal getInterest() {
		return BigDecimal.ZERO;
	}

	/** Pledge and unpledge charges in the total, before GST. */
	default BigDecimal getPledge() {
		return BigDecimal.ZERO;
	}

	/** Its amounts, item by item. */
	ChargesCalculator.Breakdown breakdown();
}
