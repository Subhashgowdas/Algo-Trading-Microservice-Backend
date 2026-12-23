package com.algotrade.authservice.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Random bearer values handed to the browser (sign-in challenges, trusted browsers, reset tokens).
 * Only their SHA-256 is stored, so a database or Redis dump holds nothing that can be replayed.
 */
public final class OpaqueTokens {

	private static final SecureRandom RANDOM = new SecureRandom();
	/** 32 random bytes as base64url: 43 characters. */
	private static final int BYTES = 32;
	/** Longer input is rejected unread. */
	public static final int MAX_LENGTH = 100;

	private OpaqueTokens() {}

	public static String generate() {
		byte[] bytes = new byte[BYTES];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	/** True for a value that could be one of these tokens: base64url, at most {@link #MAX_LENGTH}. */
	public static boolean isWellFormed(String token) {
		return token != null && !token.isEmpty() && token.length() <= MAX_LENGTH
				&& token.chars().allMatch(c -> Character.isLetterOrDigit(c) || c == '-' || c == '_');
	}

	public static String sha256(String token) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 not available", ex);
		}
	}
}
