package com.algotrade.orderservice.broker.zerodha;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;

import com.algotrade.orderservice.broker.BrokerDataException;

/** Zerodha prices read for a user somewhere other than Kite's quote API (market-data-service's ticker). */
public interface PriceFeed {

	/**
	 * @param lastPrice     the last traded price
	 * @param previousClose the previous session's close; null when not known
	 * @param at            when the price was current
	 */
	record FeedQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, Instant at) {}

	/**
	 * The prices of those it has (an instrument with none is left out).
	 *
	 * @param mode ltp (the last price only) or quote (with the previous close)
	 * @throws BrokerDataException NOT_LOGGED_IN when the user has no Zerodha login today, UNAVAILABLE when the feed
	 *                             cannot answer (then Kite is asked directly)
	 */
	Map<String, FeedQuote> quotes(long userId, Collection<String> instruments, String mode);
}
