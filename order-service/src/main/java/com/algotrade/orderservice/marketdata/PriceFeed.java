package com.algotrade.orderservice.marketdata;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.SettlementPrice;

/** Live prices read for a user from market-data-service's ticker. */
public interface PriceFeed {

	/**
	 * @param lastPrice     the last traded price
	 * @param previousClose the previous session's close; null when not known
	 * @param at            when it was last known to be the current price (its last trade may be older)
	 */
	record FeedQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, Instant at) {}

	/**
	 * The prices of those it has (an instrument with none is left out).
	 *
	 * @param mode ltp (the last price only) or quote (with the previous close)
	 * @throws BrokerDataException NOT_LOGGED_IN when the user has no login to that broker today, UNAVAILABLE when the feed
	 *                             cannot answer
	 */
	Map<String, FeedQuote> quotes(long userId, Collection<String> instruments, String mode);

	/**
	 * The verified close of {@code spot} on {@code day}, once that day is over: the exchange's own, or the broker's day close.
	 *
	 * @return empty while it is not known
	 * @throws BrokerDataException NOT_LOGGED_IN without a login to that broker today, UNAVAILABLE when it cannot be read
	 */
	default Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
		throw new BrokerDataException(BrokerDataException.Reason.UNAVAILABLE, "This feed gives no settlement prices.");
	}
}
