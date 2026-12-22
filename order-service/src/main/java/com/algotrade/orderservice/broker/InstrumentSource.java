package com.algotrade.orderservice.broker;

import java.util.List;

/** A broker that publishes the list of instruments it trades (Zerodha: once a day, as a CSV file). */
public interface InstrumentSource {

	/** The broker code, e.g. ZERODHA. */
	String code();

	/**
	 * Today's full list, downloaded with the user's broker login.
	 *
	 * @throws BrokerDataException NOT_LOGGED_IN without a login today; UNAVAILABLE when the broker
	 *                             does not answer or the list cannot be read
	 */
	List<ListedInstrument> download(long userId);
}
