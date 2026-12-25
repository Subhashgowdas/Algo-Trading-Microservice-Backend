package com.algotrade.brokerservice.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerLogins;
import com.algotrade.brokerservice.exception.BrokerException;

/**
 * Ends a user's broker session. The stored session is always forgotten, even when it has already
 * expired or the broker cannot be reached: a user must always be able to log out. The broker is
 * only told (its token revoked) while the session is still live.
 */
@Service
public class BrokerLogoutService {

	private static final Logger log = LoggerFactory.getLogger(BrokerLogoutService.class);

	private final CredentialService credentials;
	private final BrokerLogins logins;

	public BrokerLogoutService(CredentialService credentials, BrokerLogins logins) {
		this.credentials = credentials;
		this.logins = logins;
	}

	public void logout(long userId, String broker) {
		BrokerLogin login = logins.get(broker);
		String code = login.code();

		credentials.findCredentials(userId, code)
				.filter(c -> c.hasValidAccessToken(0))
				.ifPresent(c -> {
					try {
						login.logout(c);
					} catch (BrokerException ex) {
						log.warn("Broker logout call failed for broker={} ({}); clearing the stored session anyway",
								code, ex.getErrorCode());
					}
				});
		credentials.clearSession(userId, code);
		log.info("Logged out broker session: user={}, broker={}", userId, code);
	}
}
