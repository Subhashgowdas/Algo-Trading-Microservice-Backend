package com.algotrade.broker_service.session;

import java.time.Instant;

/** Tells the user's open screens about broker session changes (see {@link RedisSessionEvents}). */
public interface SessionEvents {

	/** A broker login completed: announce it and schedule the expiry warnings. */
	void sessionStarted(long userId, String brokerCode, Instant expiresAt);

	/** The session was ended on purpose (logout, new credentials, account deleted). */
	void sessionEnded(long userId, String brokerCode);

	SessionEvents NONE = new SessionEvents() {
		@Override
		public void sessionStarted(long userId, String brokerCode, Instant expiresAt) {
		}

		@Override
		public void sessionEnded(long userId, String brokerCode) {
		}
	};
}
