package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What the broker's instrument list says about a plan's instrument. The engine checks prices
 * against the tick and quantities against the lot only for a {@link Listed} instrument; anything
 * else fails the plan, because the broker would refuse the order. Paper has no list: it passes
 * no listing at all and these checks are not made.
 */
public sealed interface Listing {

	/** On the list: prices must be multiples of {@code tickSize}, quantities of {@code lotSize}. */
	record Listed(String broker, BigDecimal tickSize, int lotSize, LocalDate expiry) implements Listing {

		public Listed {
			if (tickSize == null || tickSize.signum() <= 0 || lotSize < 1) {
				throw new IllegalArgumentException("A listed instrument needs a tick size and a lot size");
			}
		}
	}

	/** Not on the list, or its contract has expired: the broker would refuse it. */
	record NotListed(String reason) implements Listing {}

	/** Today's list is not there yet (loading, failed, or the broker has none): nothing can be checked. */
	record Unavailable(String reason) implements Listing {}
}
