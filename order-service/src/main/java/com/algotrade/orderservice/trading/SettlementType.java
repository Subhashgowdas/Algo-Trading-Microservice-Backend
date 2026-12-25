package com.algotrade.orderservice.trading;

import java.util.Locale;

/** How a future or option settles at expiry. */
public enum SettlementType {
	/** Paid out in cash on the settlement price (index contracts, currency contracts). */
	CASH,
	/** The underlying is delivered at the settlement price (stock contracts). */
	PHYSICAL;

	/** The type of this name, case ignored; null for none or a name not known. */
	public static SettlementType parse(String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		try {
			return valueOf(name.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}
