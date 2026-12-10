package com.algotrade.broker_service.security.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.broker_service.security.crypto.CredentialCipher.Context;

class AesGcmCredentialCipherTest {

	private static final String KEY_1 = randomKey();
	private static final String KEY_2 = randomKey();
	private static final Context OWNER_ZERODHA = new Context(7, "ZERODHA", Context.CREDENTIALS);

	private final AesGcmCredentialCipher cipher = cipher(1, Map.of("1", KEY_1));

	@Test
	void roundTrip() {
		String sealed = cipher.encrypt("{\"apiSecret\":\"s3cr3t\"}", OWNER_ZERODHA);

		assertThat(sealed).startsWith("k1.").doesNotContain("s3cr3t");
		assertThat(cipher.decrypt(sealed, OWNER_ZERODHA)).isEqualTo("{\"apiSecret\":\"s3cr3t\"}");
	}

	@Test
	void sameValueEncryptsDifferentlyEachTime() {
		assertThat(cipher.encrypt("x", OWNER_ZERODHA)).isNotEqualTo(cipher.encrypt("x", OWNER_ZERODHA));
	}

	@Test
	void valueCopiedToAnotherUserBrokerOrColumnDoesNotDecrypt() {
		String sealed = cipher.encrypt("secret", OWNER_ZERODHA);

		assertThatThrownBy(() -> cipher.decrypt(sealed, new Context(8, "ZERODHA", Context.CREDENTIALS)))
				.isInstanceOf(CredentialCipherException.class);
		assertThatThrownBy(() -> cipher.decrypt(sealed, new Context(7, "FYERS", Context.CREDENTIALS)))
				.isInstanceOf(CredentialCipherException.class);
		assertThatThrownBy(() -> cipher.decrypt(sealed, new Context(7, "ZERODHA", Context.SESSION)))
				.isInstanceOf(CredentialCipherException.class);
	}

	@Test
	void tamperedValueIsRejected() {
		String sealed = cipher.encrypt("secret", OWNER_ZERODHA);
		int mid = sealed.length() / 2; // inside the ciphertext, never a padding-only character
		char c = sealed.charAt(mid);
		String tampered = sealed.substring(0, mid) + (c == 'A' ? 'B' : 'A') + sealed.substring(mid + 1);

		assertThatThrownBy(() -> cipher.decrypt(tampered, OWNER_ZERODHA)).isInstanceOf(CredentialCipherException.class);
		assertThatThrownBy(() -> cipher.decrypt("not-a-ciphertext", OWNER_ZERODHA))
				.isInstanceOf(CredentialCipherException.class);
	}

	@Test
	void keyRotationKeepsOldValuesReadable() {
		String oldValue = cipher.encrypt("secret", OWNER_ZERODHA);
		AesGcmCredentialCipher rotated = cipher(2, Map.of("1", KEY_1, "2", KEY_2));

		assertThat(rotated.decrypt(oldValue, OWNER_ZERODHA)).isEqualTo("secret");
		assertThat(rotated.needsReEncryption(oldValue)).isTrue();
		String newValue = rotated.encrypt("secret", OWNER_ZERODHA);
		assertThat(newValue).startsWith("k2.");
		assertThat(rotated.needsReEncryption(newValue)).isFalse();
	}

	@Test
	void valueFromARemovedKeyIsRejected() {
		String sealed = cipher.encrypt("secret", OWNER_ZERODHA);
		AesGcmCredentialCipher onlyKey2 = cipher(2, Map.of("2", KEY_2));

		assertThatThrownBy(() -> onlyKey2.decrypt(sealed, OWNER_ZERODHA))
				.isInstanceOf(CredentialCipherException.class)
				.hasMessageContaining("k1");
	}

	@Test
	void misconfiguredKeysFailAtStartup() {
		assertThatThrownBy(() -> cipher(1, Map.of())).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> cipher(1, Map.of("1", Base64.getEncoder().encodeToString(new byte[16]))))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("32 bytes");
		assertThatThrownBy(() -> cipher(1, Map.of("1", "not base64!")))
				.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> cipher(2, Map.of("1", KEY_1)))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("Active");
	}

	private static AesGcmCredentialCipher cipher(int active, Map<String, String> keys) {
		return new AesGcmCredentialCipher(new CredentialEncryptionProperties(active, keys));
	}

	private static String randomKey() {
		byte[] key = new byte[32];
		new SecureRandom().nextBytes(key);
		return Base64.getEncoder().encodeToString(key);
	}
}
