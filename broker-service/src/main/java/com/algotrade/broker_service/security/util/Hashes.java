package com.algotrade.broker_service.security.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Hash helpers for broker API signatures (e.g. Kite's session checksum). */
public final class Hashes {

	private Hashes() {
	}

	/** Lower-case hex SHA-256 of the UTF-8 bytes of {@code input}. */
	public static String sha256Hex(String input) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 algorithm not available in this JVM", e);
		}
	}
}
