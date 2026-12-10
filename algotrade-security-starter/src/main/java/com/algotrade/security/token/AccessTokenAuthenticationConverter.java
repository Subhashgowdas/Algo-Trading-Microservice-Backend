package com.algotrade.security.token;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import com.algotrade.security.AuthenticatedUser;

/**
 * Turns a verified access token into the request's {@link AuthenticatedUser}. Authorities are the
 * roles as they are ({@code ROLE_USER}) plus each scope as {@code SCOPE_<scope>}.
 */
public class AccessTokenAuthenticationConverter implements Converter<Jwt, UserAuthenticationToken> {

	@Override
	public UserAuthenticationToken convert(Jwt jwt) {
		long userId = AccessTokenDecoders.parseUserId(jwt.getSubject()); // validated by the decoder
		Set<String> roles = strings(jwt.getClaim(AccessTokenClaims.ROLES));
		Set<String> scopes = scopes(jwt.getClaim(AccessTokenClaims.SCOPE));

		List<GrantedAuthority> authorities = new ArrayList<>();
		roles.forEach(role -> authorities.add(new SimpleGrantedAuthority(role)));
		scopes.forEach(scope -> authorities.add(
				new SimpleGrantedAuthority(AccessTokenClaims.SCOPE_AUTHORITY_PREFIX + scope)));

		AuthenticatedUser user = new AuthenticatedUser(userId, jwt.getClaimAsString(AccessTokenClaims.EMAIL), roles,
				scopes);
		return new UserAuthenticationToken(jwt, user, authorities);
	}

	private static Set<String> scopes(Object claim) {
		if (claim instanceof String text) {
			Set<String> scopes = new LinkedHashSet<>();
			for (String scope : text.trim().split("\\s+")) {
				if (!scope.isEmpty()) {
					scopes.add(scope);
				}
			}
			return scopes;
		}
		return strings(claim);
	}

	private static Set<String> strings(Object claim) {
		Set<String> values = new LinkedHashSet<>();
		if (claim instanceof Collection<?> collection) {
			for (Object value : collection) {
				if (value instanceof String text && !text.isBlank()) {
					values.add(text);
				}
			}
		}
		return values;
	}
}
