package com.algotrade.authservice.util;

import java.util.Locale;

/**
 * One canonical form for email addresses: trimmed and lower-case.
 * <p>
 * Request records normalise on construction, so lookups, uniqueness, rate-limit keys and token
 * subjects all agree. The database enforces the same rule ({@code users_email_normalised} check).
 */
public final class EmailAddresses {

	private EmailAddresses() {
	}

	/** Returns the canonical form, or {@code null} when the input is {@code null}. */
	public static String normalize(String email) {
		return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
	}
}
