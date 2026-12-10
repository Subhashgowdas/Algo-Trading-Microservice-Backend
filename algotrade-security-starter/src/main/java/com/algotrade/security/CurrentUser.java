package com.algotrade.security;

import java.util.Optional;

import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The user of the current request, for code that has no {@code @AuthenticationPrincipal} parameter.
 * Controllers should prefer {@code @AuthenticationPrincipal AuthenticatedUser user}.
 */
public final class CurrentUser {

	private CurrentUser() {}

	public static Optional<AuthenticatedUser> find() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		return authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user
				? Optional.of(user)
				: Optional.empty();
	}

	/** @throws AuthenticationCredentialsNotFoundException outside an authenticated request (answered with 401) */
	public static AuthenticatedUser get() {
		return find().orElseThrow(() -> new AuthenticationCredentialsNotFoundException("No authenticated user"));
	}
}
