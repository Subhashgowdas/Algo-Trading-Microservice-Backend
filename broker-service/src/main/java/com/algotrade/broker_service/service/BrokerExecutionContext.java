package com.algotrade.broker_service.service;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.security.AuthenticatedUser;

/** Who the current request runs for: the user of the verified access token, never the request body. */
public final class BrokerExecutionContext {

	private BrokerExecutionContext() {}

	/**
	 * The authenticated request's user id.
	 *
	 * @throws BrokerException AUTHENTICATION_FAILED when there is no user
	 */
	public static long currentUserId() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		if (authentication != null && authentication.isAuthenticated()
				&& authentication.getPrincipal() instanceof AuthenticatedUser user) {
			return user.userId();
		}
		throw new BrokerException(ErrorCode.AUTHENTICATION_FAILED, "No authenticated user found");
	}
}
