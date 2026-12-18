package com.algotrade.broker_service.session;

import java.time.Duration;
import java.time.Instant;

/**
 * Where a user's broker session stands, as the screens show it.
 * <ul>
 * <li>{@link #NOT_CONNECTED}: never logged in to the broker (first-time setup).</li>
 * <li>{@link #EXPIRED}: logged in before, but that session has ended (daily reconnect).</li>
 * <li>{@link #EXPIRING_SOON}: live, but ends within the warning window.</li>
 * <li>{@link #LIVE}: live.</li>
 * </ul>
 */
public enum SessionState {
	NOT_CONNECTED, EXPIRED, EXPIRING_SOON, LIVE;

	/** Time allowed for clock differences: a session this close to its end counts as ended. */
	public static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

	/**
	 * @param expiresAt      when the current session token ends; null when there is none
	 * @param connectedBefore the user has had a broker session on this account before
	 * @param warnBefore     how long before the end the session counts as expiring soon
	 */
	public static SessionState of(Instant expiresAt, boolean connectedBefore, Instant now, Duration warnBefore) {
		if (expiresAt != null && expiresAt.isAfter(now.plus(CLOCK_SKEW))) {
			return expiresAt.isAfter(now.plus(warnBefore)) ? LIVE : EXPIRING_SOON;
		}
		return connectedBefore || expiresAt != null ? EXPIRED : NOT_CONNECTED;
	}

	public boolean isLive() {
		return this == LIVE || this == EXPIRING_SOON;
	}
}
