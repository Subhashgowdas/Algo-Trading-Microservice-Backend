package com.algotrade.orderservice.market;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class MarketDtos {

	private MarketDtos() {}

	/**
	 * One instrument's price now.
	 *
	 * @param lastPrice null: no price (not logged in to the broker today, or it does not know it)
	 * @param previousClose null when the source gives none (a typed paper price)
	 * @param change {@code lastPrice - previousClose}; null without both
	 * @param changePercent the change as a percentage of the previous close, two places
	 * @param source the broker whose feed gave it (e.g. ZERODHA), TYPED (a paper price typed by the
	 *        trader) or null (no price)
	 */
	public record MarketQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, BigDecimal change,
			BigDecimal changePercent, String source, Instant at) {}

	/**
	 * Prices in the order asked, for one account.
	 *
	 * @param note why live prices are missing, e.g. no broker login today; null when all is well
	 * @param loginNeeded a login to the broker today would give live prices
	 * @param broker the account they are for: a live broker (its own prices only) or PAPER (the
	 *        paper price feed's)
	 */
	public record MarketQuotes(List<MarketQuote> quotes, String note, boolean loginNeeded, String broker) {}

	/** The index strip, with prices. */
	public record IndexQuote(String instrument, String label, MarketQuote quote) {}

	public record Indices(List<IndexQuote> indices, String note, boolean loginNeeded, String broker) {}
}
