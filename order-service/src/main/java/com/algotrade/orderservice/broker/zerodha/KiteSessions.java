package com.algotrade.orderservice.broker.zerodha;

import java.util.Optional;

/**
 * Where the adapter gets a user's Kite session. broker-service holds the encrypted credentials and
 * the day's access token; the source that fetches them from it (and, per the design, runs only in
 * the execution gateway on the whitelisted static IP) is wired in the next step.
 */
public interface KiteSessions {

	/** The user's current session, or empty when they are not logged in to Zerodha today. */
	Optional<KiteSession> find(long userId);

	/** Kite refused the session: drop any copy kept, so the next call asks again. */
	default void forget(long userId) {
	}
}
