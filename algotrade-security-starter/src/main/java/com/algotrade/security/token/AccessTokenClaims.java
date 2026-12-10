package com.algotrade.security.token;

/**
 * The access-token contract between auth-service (issuer) and every other service.
 * <ul>
 *   <li>header {@code typ}: {@value #TYPE} (RFC 9068), {@code alg}: RS256, {@code kid}: the signing key</li>
 *   <li>{@code iss}, {@code aud} (list of service names), {@code iat}, {@code exp}, {@code jti}</li>
 *   <li>{@code sub}: the user id as a decimal string</li>
 *   <li>{@value #EMAIL}, {@value #ROLES} (list), {@value #SCOPE} (space-separated)</li>
 * </ul>
 */
public final class AccessTokenClaims {

	/** JOSE header {@code typ} of an access token; any other JWT (e.g. an ID token) is refused. */
	public static final String TYPE = "at+jwt";

	public static final String EMAIL = "email";
	public static final String ROLES = "roles";
	public static final String SCOPE = "scope";

	/** Prefix Spring Security gives scopes as authorities: {@code SCOPE_broker:read}. */
	public static final String SCOPE_AUTHORITY_PREFIX = "SCOPE_";

	private AccessTokenClaims() {}
}
