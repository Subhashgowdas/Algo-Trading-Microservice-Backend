package com.algotrade.authservice.service.twofactor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import com.algotrade.authservice.auth.config.TwoFactorProperties;

class SecretCipherTest {

	private static final byte[] KEY = filled(32, (byte) 7);
	private final SecretCipher cipher = new SecretCipher(KEY);

	@Test
	void roundTripsAndNeverRepeatsACiphertext() {
		byte[] secret = "a secret".getBytes(StandardCharsets.UTF_8);
		String first = cipher.encrypt(secret, "totp:7");

		assertThat(cipher.decrypt(first, "totp:7")).isEqualTo(secret);
		assertThat(cipher.encrypt(secret, "totp:7")).as("fresh IV").isNotEqualTo(first);
		assertThat(first).startsWith("v1.").doesNotContain("secret");
	}

	@Test
	void aCiphertextMovedToAnotherUserDoesNotDecrypt() {
		String sealed = cipher.encrypt(new byte[] { 1, 2, 3 }, "totp:7");

		assertThatThrownBy(() -> cipher.decrypt(sealed, "totp:8")).isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> new SecretCipher(filled(32, (byte) 8)).decrypt(sealed, "totp:7"))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void refusesToStartWithoutAProperKey() {
		assertThatThrownBy(() -> new SecretCipher(properties(null)))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("TWO_FACTOR_ENCRYPTION_KEY");
		assertThatThrownBy(() -> new SecretCipher(properties("c2hvcnQ=")))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("32 bytes");
	}

	private static TwoFactorProperties properties(String key) {
		return new TwoFactorProperties(true, "AlgoTrade", java.time.Duration.ofMinutes(10),
				java.time.Duration.ofMinutes(30), java.time.Duration.ofHours(2), java.time.Duration.ofDays(30), 10, key, 5, java.time.Duration.ofMinutes(15));
	}

	private static byte[] filled(int length, byte value) {
		byte[] bytes = new byte[length];
		Arrays.fill(bytes, value);
		return bytes;
	}
}
