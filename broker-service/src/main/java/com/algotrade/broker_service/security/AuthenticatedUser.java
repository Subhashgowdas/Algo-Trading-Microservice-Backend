package com.algotrade.broker_service.security;

import java.security.Principal;

/**
 * The caller, as stated by a verified access token. {@code userId} (the token's {@code uid})
 * is the only identifier this service stores data under; email is for logs and display.
 */
public record AuthenticatedUser(long userId, String email) implements Principal {

	public AuthenticatedUser {
		if (userId <= 0) {
			throw new IllegalArgumentException("userId must be positive");
		}
	}

	@Override
	public String getName() {
		return String.valueOf(userId);
	}
}
