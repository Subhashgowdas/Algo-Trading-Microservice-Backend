package com.algotrade.authservice.security.token;

import java.util.List;

import com.algotrade.security.token.Scopes;

/** Which scopes a user's access token carries, by role. */
final class AccessScopes {

	private static final List<String> USER = List.of(Scopes.PROFILE, Scopes.BROKER_READ, Scopes.BROKER_TRADE);

	private AccessScopes() {}

	static List<String> forRole(String role) {
		return switch (role) {
			case "ROLE_USER", "ROLE_ADMIN" -> USER;
			default -> List.of(Scopes.PROFILE); // an unknown role can still manage its own account, nothing else
		};
	}
}
