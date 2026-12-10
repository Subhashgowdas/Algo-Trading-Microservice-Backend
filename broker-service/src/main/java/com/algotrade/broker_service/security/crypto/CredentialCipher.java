package com.algotrade.broker_service.security.crypto;

/**
 * Encrypts broker secrets before they are stored.
 * <p>
 * Every value is bound to a context (user, broker and purpose) through authenticated
 * additional data: a ciphertext copied to another row or column fails to decrypt.
 * Ciphertexts name the key that produced them ({@code k<keyId>.<payload>}), so keys can
 * be rotated without a flag day. The local implementation uses AES-256-GCM; an AWS KMS
 * envelope implementation can replace it in production without changing callers.
 */
public interface CredentialCipher {

	String encrypt(String plaintext, Context context);

	/** @throws CredentialCipherException if the value was tampered with, moved, or its key is unknown */
	String decrypt(String ciphertext, Context context);

	/** True when the value was not produced with the active key (candidate for re-encryption). */
	boolean needsReEncryption(String ciphertext);

	/** What a ciphertext belongs to. Part of the authenticated data, never stored with it. */
	record Context(long userId, String brokerCode, String purpose) {

		public static final String CREDENTIALS = "credentials";
		public static final String SESSION = "session";

		public Context {
			if (userId <= 0 || brokerCode == null || brokerCode.isBlank() || purpose == null || purpose.isBlank()) {
				throw new IllegalArgumentException("Cipher context requires userId, brokerCode and purpose");
			}
		}

		String aad() {
			return "algotrade:broker-account:v1:" + userId + ":" + brokerCode + ":" + purpose;
		}
	}
}
