package com.algotrade.broker_service.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.broker_service.dto.BrokerAccountView;
import com.algotrade.broker_service.dto.BrokerLoginUrlResponse;
import com.algotrade.broker_service.model.BrokerCredentials;

/**
 * A user's broker accounts: stored credentials and the daily broker session.
 * Every method is scoped to one user id; secrets never leave this service except as
 * {@link BrokerCredentials} handed to broker adapters.
 */
public interface CredentialService {

	List<BrokerAccountView> listAccounts(long userId);

	/** Validates the fields against the broker's credential form and replaces any stored ones. */
	BrokerAccountView saveCredentials(long userId, String brokerCode, Map<String, String> fields);

	/** Removes the account and its secrets. Does nothing if there is none. */
	void deleteAccount(long userId, String brokerCode);

	Optional<BrokerCredentials> findCredentials(long userId, String brokerCode);

	/**
	 * Credentials with a live broker session, for trading calls.
	 *
	 * @throws com.algotrade.broker_service.exception.BrokerException AUTHENTICATION_FAILED (no account)
	 *         or SESSION_EXPIRED (log in to the broker again)
	 */
	BrokerCredentials getActiveCredentials(long userId, String brokerCode);

	/** The broker's login page; {@code state} must come back with the request token. */
	BrokerLoginUrlResponse loginUrl(long userId, String brokerCode, String state);

	/** Exchanges the broker's one-time request token for a session and stores it. */
	BrokerAccountView connectSession(long userId, String brokerCode, String requestToken);

	/** Forgets the broker session (after a broker logout or a rejected token). */
	void clearSession(long userId, String brokerCode);

	/** Removes ended session tokens from the database; returns how many. */
	int sweepExpiredSessions();
}
