package com.algotrade.authservice.service.twofactor;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Time-based one-time passwords (RFC 6238) as authenticator apps use them: HMAC-SHA1, 6 digits,
 * 30-second steps, a 160-bit secret shown as Base32.
 */
public final class Totp {

	public static final int DIGITS = 6;
	public static final long PERIOD_SECONDS = 30;
	/** Steps accepted either side of now: one, for clocks that are a little off. */
	public static final int WINDOW = 1;
	private static final int SECRET_BYTES = 20;
	private static final int[] POWERS = { 1, 10, 100, 1_000, 10_000, 100_000, 1_000_000 };

	private Totp() {}

	public static byte[] newSecret(SecureRandom random) {
		byte[] secret = new byte[SECRET_BYTES];
		random.nextBytes(secret);
		return secret;
	}

	public static long stepAt(Instant time) {
		return Math.floorDiv(time.getEpochSecond(), PERIOD_SECONDS);
	}

	/** The code for one step (RFC 4226 dynamic truncation). */
	public static String codeAt(byte[] secret, long step) {
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(secret, "HmacSHA1"));
			byte[] hash = mac.doFinal(longBytes(step));
			int offset = hash[hash.length - 1] & 0x0f;
			int binary = ((hash[offset] & 0x7f) << 24) | ((hash[offset + 1] & 0xff) << 16)
					| ((hash[offset + 2] & 0xff) << 8) | (hash[offset + 3] & 0xff);
			return String.format("%0" + DIGITS + "d", binary % POWERS[DIGITS]);
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("HmacSHA1 not available", ex);
		}
	}

	/**
	 * The step whose code equals {@code code}, searching {@link #WINDOW} steps around
	 * {@code currentStep}, or -1. Every candidate is compared in constant time.
	 */
	public static long matchingStep(byte[] secret, String code, long currentStep) {
		if (code == null || code.length() != DIGITS || !code.chars().allMatch(Character::isDigit)) {
			return -1;
		}
		byte[] given = code.getBytes(StandardCharsets.US_ASCII);
		long match = -1;
		for (long step = currentStep - WINDOW; step <= currentStep + WINDOW; step++) {
			byte[] expected = codeAt(secret, step).getBytes(StandardCharsets.US_ASCII);
			if (MessageDigest.isEqual(expected, given) && match < 0) {
				match = step;
			}
		}
		return match;
	}

	/** The link an authenticator app reads from the QR code (Key Uri Format). */
	public static String otpauthUri(String issuer, String account, String base32Secret) {
		String label = encode(issuer) + ":" + encode(account);
		return "otpauth://totp/" + label + "?secret=" + base32Secret + "&issuer=" + encode(issuer)
				+ "&algorithm=SHA1&digits=" + DIGITS + "&period=" + PERIOD_SECONDS;
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

	private static byte[] longBytes(long value) {
		byte[] bytes = new byte[8];
		for (int i = 7; i >= 0; i--) {
			bytes[i] = (byte) (value & 0xff);
			value >>>= 8;
		}
		return bytes;
	}
}
