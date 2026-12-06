package com.algotrade.security.token;

import java.util.Collection;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import com.algotrade.security.AuthenticatedUser;

/** An authenticated request: the principal is the {@link AuthenticatedUser}, the verified token is kept aside. */
public class UserAuthenticationToken extends AbstractAuthenticationToken {

	private static final long serialVersionUID = 1L;

	private final transient Jwt token;
	private final AuthenticatedUser user;

	public UserAuthenticationToken(Jwt token, AuthenticatedUser user, Collection<? extends GrantedAuthority> authorities) {
		super(authorities);
		this.token = token;
		this.user = user;
		setAuthenticated(true);
	}

	@Override
	public AuthenticatedUser getPrincipal() {
		return user;
	}

	/** Never the raw token: it must not end up in logs or serialised sessions. */
	@Override
	public Object getCredentials() {
		return "";
	}

	public Jwt getToken() {
		return token;
	}

	@Override
	public String getName() {
		return user.getName();
	}
}
