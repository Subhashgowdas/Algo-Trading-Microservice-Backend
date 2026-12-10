package com.algotrade.authservice.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * One canonical form for email addresses: trimmed and lower-case.
 * <p>
 * Request records normalise on construction, so lookups, uniqueness, rate-limit keys and token
 * subjects all agree. The database enforces the same rule ({@code users_email_normalised} check).
 */
public final class EmailAddresses {

	private static final int FINGERPRINT_HEX_CHARS = 32; // 128 bits

	private EmailAddresses() {
	}

	/** Returns the canonical form, or {@code null} when the input is {@code null}. */
	public static String normalize(String email) {
		return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
	}

	/**
	 * A stable stand-in for an address in Redis key names: the first 32 hex characters of the
	 * SHA-256 of its canonical form. Keeps email addresses out of Redis (key listings, memory
	 * dumps, monitoring tools); it is not a secret.
	 */
	public static String fingerprint(String email) {
		String canonical = email == null ? "" : normalize(email);
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest).substring(0, FINGERPRINT_HEX_CHARS);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 not available", ex);
		}
	}
}
