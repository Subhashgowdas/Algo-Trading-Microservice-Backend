package com.algotrade.orderservice.broker.port;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.PriceRead;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.discipline.Quote;

/** The prices an account trades on: what a plan is judged at and what screens show. */
public interface BrokerPrices {

	/**
	 * The latest traded price, as of now.
	 *
	 * @return empty when the instrument has no price
	 * @throws BrokerDataException when it cannot be read
	 */
	Optional<Quote> quote(long userId, String instrument);

	/**
	 * Last price and previous close of each instrument, in one request. Instruments without a price
	 * are left out.
	 *
	 * @throws BrokerDataException when they cannot be read
	 */
	Map<String, DayQuote> dayQuotes(long userId, Collection<String> instruments);

	/**
	 * The verified close of {@code spot} (an NSE or BSE instrument, as a plan's snapshot names it) on
	 * {@code day}: what a contract expiring that day settles at.
	 *
	 * @return empty while it is not known (the day is not over, or its close is not out)
	 * @throws BrokerDataException when it cannot be read, or these prices give none (UNAVAILABLE, with why)
	 */
	default Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
		throw new BrokerDataException(BrokerDataException.Reason.UNAVAILABLE,
				"No settlement prices here: settle the expired contract by hand.");
	}

	/** The day quotes for a screen: never throws; what could not be read is said in the note. */
	default PriceRead read(long userId, Collection<String> instruments) {
		try {
			return new PriceRead(dayQuotes(userId, instruments), null, false);
		} catch (BrokerDataException e) {
			return new PriceRead(Map.of(), e.getMessage(), e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN);
		}
	}
}
