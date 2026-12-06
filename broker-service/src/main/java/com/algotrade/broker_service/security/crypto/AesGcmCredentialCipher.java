package com.algotrade.broker_service.security.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

/**
 * AES-256-GCM {@link CredentialCipher} with locally held keys.
 * <p>
 * Output: {@code k<keyId>.<base64url(12-byte IV | ciphertext | 16-byte tag)>}. A fresh random IV
 * is used for every value. The context is passed as AAD, so decryption fails if the value is
 * presented for a different user, broker or purpose.
 */
@Component
public class AesGcmCredentialCipher implements CredentialCipher {

	private static final String TRANSFORMATION = "AES/GCM/NoPadding";
	private static final int IV_BYTES = 12;
	private static final int TAG_BITS = 128;
	private static final int KEY_BYTES = 32;

	private final SecureRandom random = new SecureRandom();
	private final Map<Integer, SecretKey> keys;
	private final int activeKeyId;

	public AesGcmCredentialCipher(CredentialEncryptionProperties properties) {
		if (properties.keys() == null || properties.keys().isEmpty()) {
			throw new IllegalStateException("app.credentials.encryption.keys is empty: set CREDENTIALS_ENCRYPTION_KEY");
		}
		Map<Integer, SecretKey> loaded = new HashMap<>();
		properties.keys().forEach((id, encoded) -> {
			if (encoded == null || encoded.isBlank()) {
				return; // optional slot, e.g. a rotation key that is not set
			}
			byte[] raw;
			try {
				raw = Base64.getDecoder().decode(encoded.trim());
			} catch (IllegalArgumentException ex) {
				throw new IllegalStateException("Credential encryption key " + id + " is not valid base64");
			}
			if (raw.length != KEY_BYTES) {
				throw new IllegalStateException("Credential encryption key " + id + " must be 32 bytes (AES-256), got "
						+ raw.length + "; generate one with: openssl rand -base64 32");
			}
			loaded.put(parseKeyId(id), new SecretKeySpec(raw, "AES"));
		});
		if (!loaded.containsKey(properties.activeKeyId())) {
			throw new IllegalStateException("Active credential key " + properties.activeKeyId() + " is not configured");
		}
		this.keys = Map.copyOf(loaded);
		this.activeKeyId = properties.activeKeyId();
	}

	@Override
	public String encrypt(String plaintext, Context context) {
		if (plaintext == null) {
			throw new IllegalArgumentException("Nothing to encrypt");
		}
		byte[] iv = new byte[IV_BYTES];
		random.nextBytes(iv);
		try {
			Cipher cipher = Cipher.getInstance(TRANSFORMATION);
			cipher.init(Cipher.ENCRYPT_MODE, keys.get(activeKeyId), new GCMParameterSpec(TAG_BITS, iv));
			cipher.updateAAD(context.aad().getBytes(StandardCharsets.UTF_8));
			byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
			byte[] payload = ByteBuffer.allocate(IV_BYTES + sealed.length).put(iv).put(sealed).array();
			return "k" + activeKeyId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(payload);
		} catch (GeneralSecurityException ex) {
			throw new CredentialCipherException("Credential encryption failed", ex);
		}
	}

	@Override
	public String decrypt(String ciphertext, Context context) {
		Parsed parsed = parse(ciphertext);
		SecretKey key = keys.get(parsed.keyId());
		if (key == null) {
			throw new CredentialCipherException("Credential was encrypted with unknown key k" + parsed.keyId());
		}
		try {
			Cipher cipher = Cipher.getInstance(TRANSFORMATION);
			cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, parsed.payload(), 0, IV_BYTES));
			cipher.updateAAD(context.aad().getBytes(StandardCharsets.UTF_8));
			byte[] plain = cipher.doFinal(parsed.payload(), IV_BYTES, parsed.payload().length - IV_BYTES);
			return new String(plain, StandardCharsets.UTF_8);
		} catch (GeneralSecurityException ex) {
			// Wrong context, wrong key or tampered data: indistinguishable on purpose.
			throw new CredentialCipherException("Credential could not be decrypted");
		}
	}

	@Override
	public boolean needsReEncryption(String ciphertext) {
		return parse(ciphertext).keyId() != activeKeyId;
	}

	private static Parsed parse(String ciphertext) {
		if (ciphertext == null || !ciphertext.startsWith("k")) {
			throw new CredentialCipherException("Malformed credential ciphertext");
		}
		int dot = ciphertext.indexOf('.');
		if (dot < 2) {
			throw new CredentialCipherException("Malformed credential ciphertext");
		}
		try {
			int keyId = Integer.parseInt(ciphertext.substring(1, dot));
			byte[] payload = Base64.getUrlDecoder().decode(ciphertext.substring(dot + 1));
			if (payload.length <= IV_BYTES + TAG_BITS / 8) {
				throw new CredentialCipherException("Malformed credential ciphertext");
			}
			return new Parsed(keyId, payload);
		} catch (IllegalArgumentException ex) {
			throw new CredentialCipherException("Malformed credential ciphertext");
		}
	}

	private static int parseKeyId(String id) {
		try {
			int value = Integer.parseInt(id.trim());
			if (value <= 0) {
				throw new NumberFormatException();
			}
			return value;
		} catch (NumberFormatException ex) {
			throw new IllegalStateException("Credential key ids must be positive integers, got '" + id + "'");
		}
	}

	private record Parsed(int keyId, byte[] payload) {}
}
