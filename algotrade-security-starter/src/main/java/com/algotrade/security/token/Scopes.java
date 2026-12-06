package com.algotrade.security.token;

/**
 * Scopes in access tokens: what a token lets its holder do. auth-service decides which a user
 * gets; each service requires the ones its endpoints need ({@code hasAuthority("SCOPE_" + ...)}).
 * A future service token (e.g. prediction-service) gets only the scopes that service needs.
 */
public final class Scopes {

	/** Read and change one's own account (auth-service /api/users/**). */
	public static final String PROFILE = "profile";

	/** See broker accounts, portfolio, orders and market data. */
	public static final String BROKER_READ = "broker:read";

	/** Change anything at a broker: credentials, broker login, orders. */
	public static final String BROKER_TRADE = "broker:trade";

	private Scopes() {}

	public static String authority(String scope) {
		return AccessTokenClaims.SCOPE_AUTHORITY_PREFIX + scope;
	}
}
