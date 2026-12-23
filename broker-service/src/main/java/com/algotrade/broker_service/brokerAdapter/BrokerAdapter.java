package com.algotrade.broker_service.brokerAdapter;

import com.algotrade.broker_service.dto.BrokerTokenResponse;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.model.BrokerCredentials;

/**
 * What broker-service needs from a broker: the daily login (login page, token exchange) and the
 * logout. Orders, prices and the portfolio are not here: order-service talks to the broker itself
 * (its {@code broker} package), with the session it reads from broker-service.
 * <p>
 * Adapters are stateless: decrypted {@link BrokerCredentials} are passed per call and never kept.
 */
public interface BrokerAdapter {

	/**
	 * @return standardized uppercase broker code (e.g., "ZERODHA", "UPSTOX", "DHAN")
	 */
	String getBrokerName();

	/**
	 * Build the broker's OAuth login/consent URL for the user.
	 *
	 * @param state opaque value the broker must hand back unchanged to the redirect page as the
	 *              {@code state} query parameter (login-CSRF protection, see BrokerLoginStateService)
	 */
	String getAuthorizationUrl(String apiKey, String redirectUri, String state);

	/**
	 * Exchange the OAuth callback request token/code for a daily access token.
	 */
	BrokerTokenResponse exchangeRequestToken(
			String requestToken,
			String apiKey,
			String apiSecret,
			String redirectUri);

	/**
	 * Invalidate the active broker session/access token on the broker side.
	 *
	 * @throws BrokerException UNSUPPORTED_OPERATION when the broker has no logout call
	 */
	default void logout(BrokerCredentials credentials) {
		throw BrokerException.builder(ErrorCode.UNSUPPORTED_OPERATION, getBrokerName() + " does not support session logout")
				.brokerCode(getBrokerName())
				.build();
	}
}
