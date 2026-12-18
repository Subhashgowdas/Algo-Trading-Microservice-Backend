package com.algotrade.orderservice.broker;

import java.math.BigDecimal;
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
}
