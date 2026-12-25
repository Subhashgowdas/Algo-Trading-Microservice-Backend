package com.algotrade.security.token;

/**
 * Scopes in access tokens: what a token lets its holder do. auth-service gives a user the
 * permissions of their roles (database tables roles, role_permissions, user_roles) plus
 * {@link #PROFILE}; each service requires the ones its endpoints need
 * ({@code hasAuthority("SCOPE_" + ...)}). Services never check role names, so roles can be
 * created and changed without a release; a new scope comes with the code that checks it and a
 * row in the permissions table.
 * A future service token (e.g. prediction-service) gets only the scopes that service needs.
 */
public final class Scopes {

	/** Read and change one's own account (auth-service /api/users/**). */
	public static final String PROFILE = "profile";

	/** See broker accounts, portfolio, orders and market data. */
	public static final String BROKER_READ = "broker:read";

	/** Change anything at a broker: credentials, broker login, orders. */
	public static final String BROKER_TRADE = "broker:trade";

	/** Run the broker catalogue: validate, publish and roll back broker metadata. Admins only. */
	public static final String BROKER_ADMIN = "broker:admin";

	/** Create and edit roles and assign them to users (auth-service /api/admin/**). */
	public static final String ROLES_MANAGE = "roles:manage";

	/** Set the platform's trading defaults and guard rails (order-service /api/admin/settings). Admins only. */
	public static final String SETTINGS_DEFAULTS = "settings:defaults";

	/** Set one's own trading settings on top of the defaults (order-service /api/settings/me). */
	public static final String SETTINGS_OWN = "settings:own";

	/** Edit email templates, see and resend emails, run reports (auth-service and notification-service). Admins only. */
	public static final String NOTIFICATIONS_MANAGE = "notifications:manage";

	private Scopes() {}

	public static String authority(String scope) {
		return AccessTokenClaims.SCOPE_AUTHORITY_PREFIX + scope;
	}
}
