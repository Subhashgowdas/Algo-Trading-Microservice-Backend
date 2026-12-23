package com.algotrade.authservice.service.twofactor;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import com.algotrade.authservice.auth.config.TwoFactorProperties;

/**
 * Encrypts authenticator secrets with AES-256-GCM ({@code app.two-factor.encryption-key}). Each value
 * is bound to a context (the user it belongs to) as associated data, so a ciphertext copied to another
 * user's row does not decrypt. Format: {@code v1.} + base64url(iv | ciphertext | tag).
 */
@Component
public class SecretCipher {

	private static final String VERSION = "v1.";
	private static final int IV_BYTES = 12;
	private static final int TAG_BITS = 128;

	private final SecretKeySpec key;
	private final SecureRandom random = new SecureRandom();

	@Autowired
	public SecretCipher(TwoFactorProperties properties) {
		this(decodeKey(properties.encryptionKey()));
	}

	SecretCipher(byte[] key) {
		this.key = new SecretKeySpec(key, "AES");
	}

	private static byte[] decodeKey(String base64) {
		if (!StringUtils.hasText(base64)) {
			throw new IllegalStateException("app.two-factor.encryption-key is required: set TWO_FACTOR_ENCRYPTION_KEY "
					+ "to 32 random bytes, base64 (openssl rand -base64 32)");
		}
		byte[] key = Base64.getDecoder().decode(base64.trim());
		if (key.length != 32) {
			throw new IllegalStateException("app.two-factor.encryption-key must be 32 bytes, base64");
		}
		return key;
	}

	public String encrypt(byte[] plaintext, String context) {
		try {
			byte[] iv = new byte[IV_BYTES];
			random.nextBytes(iv);
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
			cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
			byte[] body = cipher.doFinal(plaintext);
			byte[] out = new byte[IV_BYTES + body.length];
			System.arraycopy(iv, 0, out, 0, IV_BYTES);
			System.arraycopy(body, 0, out, IV_BYTES, body.length);
			return VERSION + Base64.getUrlEncoder().withoutPadding().encodeToString(out);
		} catch (GeneralSecurityException ex) {
			throw new IllegalStateException("Could not encrypt", ex);
		}
	}

	/** Throws IllegalStateException when the value was not encrypted with this key and context. */
	public byte[] decrypt(String sealed, String context) {
		if (sealed == null || !sealed.startsWith(VERSION)) {
			throw new IllegalStateException("Unknown secret format");
		}
		try {
			byte[] raw = Base64.getUrlDecoder().decode(sealed.substring(VERSION.length()));
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_BYTES));
			cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
			return cipher.doFinal(raw, IV_BYTES, raw.length - IV_BYTES);
		} catch (GeneralSecurityException | IllegalArgumentException ex) {
			throw new IllegalStateException("Could not decrypt the secret (wrong key or context)", ex);
		}
	}
}
