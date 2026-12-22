package com.algotrade.orderservice.broker;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.discipline.Quote;

/**
 * A live broker's market and account data, for the discipline engine: the price a plan is judged
 * at and the money it may use. (The paper broker has its own price book and account.)
 */
public interface BrokerData {

	/** The broker code plans carry, e.g. ZERODHA. */
	String code();

	/**
	 * The latest traded price, as of now.
	 *
	 * @return empty when the broker does not know the instrument
	 * @throws BrokerDataException when it cannot be read
	 */
	Optional<Quote> quote(long userId, String instrument);

	/**
	 * Money free for a new position in the instrument's segment (Zerodha: the segment's net margin).
	 *
	 * @throws BrokerDataException when it cannot be read
	 */
	BigDecimal availableFunds(long userId, String instrument);

	/**
	 * Last price and previous close of each instrument, in one request: the watchlist and the index
	 * strip. Instruments the broker does not know are left out of the map. A broker that cannot give
	 * them gives none.
	 *
	 * @throws BrokerDataException when they cannot be read
	 */
	default Map<String, DayQuote> dayQuotes(long userId, Collection<String> instruments) {
		return Map.of();
	}

	/**
	 * The positions the broker holds today, whoever placed them.
	 *
	 * @throws BrokerDataException when they cannot be read
	 */
	default List<BrokerPosition> positions(long userId) {
		return List.of();
	}

	/**
	 * The margin {@code orders} need together (a hedge needs less than its legs alone), or empty when
	 * the broker cannot price a basket.
	 *
	 * @throws BrokerDataException when it cannot be read
	 */
	default java.util.Optional<BasketMargin> basketMargin(long userId, List<MarginOrder> orders) {
		return java.util.Optional.empty();
	}

	/**
	 * The shares in the demat account.
	 *
	 * @throws BrokerDataException when they cannot be read
	 */
	default List<BrokerHolding> holdings(long userId) {
		return List.of();
	}
}
