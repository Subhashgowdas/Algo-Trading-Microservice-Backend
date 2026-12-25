package com.algotrade.orderservice.charges;

import java.math.BigDecimal;

/**
 * A row of what trading cost: a fill ({@link FillCharge}), a correction of one ({@link ChargeAdjustment}),
 * or an expiry settlement ({@link ExpirySettlement}). Reports add them up without asking which it is.
 */
public interface Charged {

	long getUserId();

	String getBrokerCode();

	String getInstrument();

	/** Null when not recorded (no rate covered it): then its items are zeros, not known amounts. */
	BigDecimal getTotal();

	/** Its amounts, item by item. */
	ChargesCalculator.Breakdown breakdown();
}
