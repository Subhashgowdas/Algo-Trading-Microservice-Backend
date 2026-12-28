package com.algotrade.security.brokersession;

import java.util.Optional;

/** Where a user's session at one broker comes from (broker-service holds it). */
public interface BrokerSessions {

	/**
	 * The user's current session, or empty when they are not logged in to the broker today.
	 *
	 * @throws BrokerSessionException when it cannot be read: that is not "not logged in"
	 */
	Optional<BrokerSession> find(long userId);

	/** The broker refused the session: drop any copy kept, so the next call asks again. */
	default void forget(long userId) {
	}
}
