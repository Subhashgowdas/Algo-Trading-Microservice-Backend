package com.algotrade.orderservice.broker.model;

import java.util.Map;

/**
 * Day quotes for a screen, with why some are missing.
 *
 * @param quotes      by instrument; an instrument left out has no price
 * @param note        why prices could not be read, or null
 * @param loginNeeded the trader has no login today at the broker the prices come from
 */
public record PriceRead(Map<String, DayQuote> quotes, String note, boolean loginNeeded) {

	public PriceRead {
		quotes = Map.copyOf(quotes);
	}
}
