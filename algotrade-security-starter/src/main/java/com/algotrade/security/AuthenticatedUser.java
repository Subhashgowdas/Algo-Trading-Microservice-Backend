package com.algotrade.security;

import java.security.Principal;
import java.util.Set;

/**
 * The caller, as stated by a verified access token.
 *
 * @param userId auth-service's user id (the token's {@code sub}). The only key services store data under.
 * @param email  for display and logs; it can change, so never key data by it
 * @param roles  e.g. {@code ROLE_USER}
 * @param scopes what the token allows, e.g. {@code broker:read}
 */
public record AuthenticatedUser(long userId, String email, Set<String> roles, Set<String> scopes)
		implements Principal {

	public AuthenticatedUser {
		if (userId <= 0) {
			throw new IllegalArgumentException("userId must be positive");
		}
		roles = Set.copyOf(roles);
		scopes = Set.copyOf(scopes);
	}

	public boolean hasScope(String scope) {
		return scopes.contains(scope);
	}

	public boolean hasRole(String role) {
		return roles.contains(role);
	}

	/** The user id: what Spring Security, logs and auditing see as the name. */
	@Override
	public String getName() {
		return String.valueOf(userId);
	}
}
