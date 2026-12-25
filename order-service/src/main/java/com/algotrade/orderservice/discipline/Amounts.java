package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money arithmetic and wording shared by the checks. */
final class Amounts {

	static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private Amounts() {}

	static BigDecimal percentOf(BigDecimal amount, BigDecimal percent) {
		return amount.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
	}

	/** A loss as a positive amount (zero for a profit). */
	static BigDecimal loss(BigDecimal pnl) {
		return pnl.signum() < 0 ? pnl.negate() : BigDecimal.ZERO;
	}

	static boolean positive(BigDecimal value) {
		return value != null && value.signum() > 0;
	}

	static String money(BigDecimal amount) {
		return "₹" + amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
	}

	static String plain(BigDecimal number) {
		return number.stripTrailingZeros().toPlainString();
	}
}
