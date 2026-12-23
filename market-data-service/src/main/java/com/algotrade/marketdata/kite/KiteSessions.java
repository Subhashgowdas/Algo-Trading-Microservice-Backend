package com.algotrade.marketdata.kite;

import java.util.Optional;

/** Where a user's Kite session comes from (broker-service holds it). */
public interface KiteSessions {

	/**
	 * The user's current session, or empty when they are not logged in to Zerodha today.
	 *
	 * @throws MarketDataException UNAVAILABLE when the source cannot be reached
	 */
	Optional<KiteSession> find(long userId);

	/** Kite refused the session: drop any copy kept, so the next call asks again. */
	default void forget(long userId) {
	}
}
