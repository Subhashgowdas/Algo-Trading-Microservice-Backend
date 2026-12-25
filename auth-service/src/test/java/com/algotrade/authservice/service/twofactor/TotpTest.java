package com.algotrade.authservice.service.twofactor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** RFC 6238 appendix B vectors (SHA-1), cut to the 6 digits authenticator apps show. */
class TotpTest {

	private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

	@ParameterizedTest
	@CsvSource({ "59,287082", "1111111109,081804", "1111111111,050471", "1234567890,005924",
			"2000000000,279037", "20000000000,353130" })
	void matchesTheRfcVectors(long epochSecond, String code) {
		assertThat(Totp.codeAt(RFC_SECRET, Totp.stepAt(Instant.ofEpochSecond(epochSecond)))).isEqualTo(code);
	}

	@Test
	void acceptsOneStepEitherSideAndSaysWhichStep() {
		long now = Totp.stepAt(Instant.ofEpochSecond(1_234_567_890));
		assertThat(Totp.matchingStep(RFC_SECRET, Totp.codeAt(RFC_SECRET, now - 1), now)).isEqualTo(now - 1);
		assertThat(Totp.matchingStep(RFC_SECRET, Totp.codeAt(RFC_SECRET, now + 1), now)).isEqualTo(now + 1);
		assertThat(Totp.matchingStep(RFC_SECRET, Totp.codeAt(RFC_SECRET, now - 2), now)).isEqualTo(-1);
	}

	@Test
	void rejectsAnythingButSixDigits() {
		long now = 41_152_263;
		assertThat(Totp.matchingStep(RFC_SECRET, null, now)).isEqualTo(-1);
		assertThat(Totp.matchingStep(RFC_SECRET, "12345", now)).isEqualTo(-1);
		assertThat(Totp.matchingStep(RFC_SECRET, "12345a", now)).isEqualTo(-1);
		assertThat(Totp.matchingStep(RFC_SECRET, "1234567", now)).isEqualTo(-1);
	}

	@Test
	void base32RoundTripsAndMatchesRfc4648() {
		assertThat(Base32.encode("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
		assertThat(new String(Base32.decode("mzxw 6ytb-oi======"), StandardCharsets.US_ASCII)).isEqualTo("foobar");
		byte[] secret = Totp.newSecret(new SecureRandom());
		assertThat(Base32.decode(Base32.encode(secret))).isEqualTo(secret);
		assertThatThrownBy(() -> Base32.decode("MZ1W")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void otpauthUriNamesTheIssuerAndAccount() {
		assertThat(Totp.otpauthUri("AlgoTrade", "owner+1@example.com", "MZXW6YTBOI")).isEqualTo(
				"otpauth://totp/AlgoTrade:owner%2B1%40example.com?secret=MZXW6YTBOI&issuer=AlgoTrade"
						+ "&algorithm=SHA1&digits=6&period=30");
	}

	@Test
	void backupCodesAreReadableAndMatchHoweverTyped() {
		var codes = BackupCodes.generate(10, new SecureRandom());
		assertThat(codes).hasSize(10).allMatch(c -> c.matches("[2-9A-HJKMNP-Z]{5}-[2-9A-HJKMNP-Z]{5}"));
		String code = codes.get(0);
		assertThat(BackupCodes.hash(7, code.toLowerCase().replace("-", " "))).isEqualTo(BackupCodes.hash(7, code));
		assertThat(BackupCodes.hash(8, code)).as("bound to the user").isNotEqualTo(BackupCodes.hash(7, code));
		assertThat(BackupCodes.looksLikeBackupCode("123456")).isFalse();
	}
}
