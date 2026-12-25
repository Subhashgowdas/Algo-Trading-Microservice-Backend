package com.algotrade.brokerservice.broker;

import java.time.Duration;
import java.time.Instant;

import com.algotrade.brokerservice.model.BrokerCredentials;

/**
 * What broker-service needs from a broker: the daily login and the logout. Orders and the account
 * belong to order-service, prices and instruments to market-data-service; each reads the session
 * from here.
 * <p>
 * Stateless: decrypted {@link BrokerCredentials} come with each call and are never kept.
 */
public interface BrokerLogin {

	/** The longest any broker session is trusted, whatever the broker says. */
	Duration MAX_SESSION = Duration.ofHours(24);

	/** The broker's code, upper case, e.g. ZERODHA. */
	String code();

	/**
	 * The broker's login page for this user.
	 *
	 * @param state must come back unchanged with the request token (login-CSRF protection, see
	 *              {@code BrokerLoginStateService})
	 */
	String loginUrl(BrokerCredentials credentials, String state);

	/** Exchanges the one-time request token from the login redirect for the day's session. */
	BrokerSession exchangeToken(BrokerCredentials credentials, String requestToken);

	/** Ends the session at the broker (revokes its token). */
	void logout(BrokerCredentials credentials);

	/**
	 * When a session issued at {@code issuedAt} ends by the broker's own rule, e.g. Zerodha's 06:00 IST
	 * reset. A broker without a fixed reset time keeps the default, {@link #MAX_SESSION}.
	 */
	default Instant sessionEndsAt(Instant issuedAt) {
		return issuedAt.plus(MAX_SESSION);
	}
}
