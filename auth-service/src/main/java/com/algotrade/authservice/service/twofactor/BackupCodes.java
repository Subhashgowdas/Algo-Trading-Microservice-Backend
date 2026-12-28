package com.algotrade.authservice.service.twofactor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Backup codes: 10 characters (50 random bits) from an alphabet without look-alikes (no 0/O,
 * 1/I/L), shown as {@code ABCDE-FGHJK}. Stored as a SHA-256 bound to the user: the codes are random
 * enough that a slow hash adds nothing, and the per-user limit on wrong codes stops guessing.
 */
public final class BackupCodes {

	private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"; // 31 characters
	private static final int LENGTH = 10;

	private BackupCodes() {}

	public static List<String> generate(int count, SecureRandom random) {
		List<String> codes = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			StringBuilder code = new StringBuilder(LENGTH + 1);
			for (int j = 0; j < LENGTH; j++) {
				if (j == LENGTH / 2) {
					code.append('-');
				}
				code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
			}
			codes.add(code.toString());
		}
		return codes;
	}

	/** Upper case, without spaces and dashes: "abcde fghjk" and "ABCDE-FGHJK" are the same code. */
	public static String normalize(String code) {
		return code == null ? "" : code.toUpperCase(Locale.ROOT).replaceAll("[^0-9A-Z]", "");
	}

	public static boolean looksLikeBackupCode(String code) {
		return normalize(code).length() == LENGTH;
	}

	public static String hash(long userId, String code) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest((userId + ":" + normalize(code)).getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 not available", ex);
		}
	}
}
