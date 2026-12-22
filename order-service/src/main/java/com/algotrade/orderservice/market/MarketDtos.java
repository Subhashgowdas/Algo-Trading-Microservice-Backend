package com.algotrade.orderservice.market;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class MarketDtos {

	private MarketDtos() {}

	/**
	 * One instrument's price now.
	 *
	 * @param lastPrice null: no price (not logged in to Zerodha today, or Kite does not know it)
	 * @param previousClose null on paper, which has no history
	 * @param change {@code lastPrice - previousClose}; null without both
	 * @param changePercent the change as a percentage of the previous close, two places
	 * @param source ZERODHA (Kite), PAPER (the paper price book) or null (no price)
	 */
	public record MarketQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, BigDecimal change,
			BigDecimal changePercent, String source, Instant at) {}

	/**
	 * Prices in the order asked.
	 *
	 * @param note why live prices are missing, e.g. no Zerodha login today; null when all is well
	 * @param loginNeeded a Zerodha login today would give live prices
	 */
	public record MarketQuotes(List<MarketQuote> quotes, String note, boolean loginNeeded) {}

	/** The index strip, with prices. */
	public record IndexQuote(String instrument, String label, MarketQuote quote) {}

	public record Indices(List<IndexQuote> indices, String note, boolean loginNeeded) {}
}
