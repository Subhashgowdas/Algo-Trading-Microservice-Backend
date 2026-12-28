package com.algotrade.authservice.service.twofactor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.algotrade.authservice.auth.config.TwoFactorProperties;
import com.algotrade.authservice.entity.UserTwoFactor;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.exception.TwoFactorStateException;
import com.algotrade.authservice.repository.BackupCodeRepository;
import com.algotrade.authservice.repository.UserTwoFactorRepository;
import com.algotrade.authservice.service.ratelimit.InMemoryRateLimiter;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Method;
import com.algotrade.authservice.support.MapCache;

class TwoFactorServiceTest {

	private static final long USER = 7;
	private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

	private final UserTwoFactorRepository twoFactors = mock(UserTwoFactorRepository.class);
	private final BackupCodeRepository backupCodes = mock(BackupCodeRepository.class);
	private final TrustedDeviceService trustedDevices = mock(TrustedDeviceService.class);
	private final InMemoryRateLimiter rateLimiter = new InMemoryRateLimiter();
	private final MapCache cache = new MapCache();
	private final SecretCipher cipher = new SecretCipher(key());
	private TwoFactorService service;

	@BeforeEach
	void setUp() {
		service = service(true);
	}

	private TwoFactorService service(boolean required) {
		TwoFactorProperties properties = new TwoFactorProperties(required, "AlgoTrade", Duration.ofMinutes(10),
				Duration.ofMinutes(30), Duration.ofHours(2), Duration.ofDays(30), 10, null, 5, Duration.ofMinutes(15));
		return new TwoFactorService(twoFactors, backupCodes, trustedDevices, cipher, rateLimiter, cache,
				properties, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void setupShowsTheSecretAndEnablesOnTheRightCode() {
		service.prepareSetup(USER);
		var enrollment = service.enrollment(USER, "owner@example.com");
		assertThat(enrollment.otpauthUri()).contains("secret=" + enrollment.secret()).contains("AlgoTrade:owner");

		List<String> codes = service.enable(USER, currentCode(enrollment.secret()));

		assertThat(codes).hasSize(10).doesNotHaveDuplicates();
		ArgumentCaptor<UserTwoFactor> saved = ArgumentCaptor.forClass(UserTwoFactor.class);
		verify(twoFactors).save(saved.capture());
		assertThat(saved.getValue().getSecretCiphertext()).doesNotContain(enrollment.secret());
		assertThat(cipher.decrypt(saved.getValue().getSecretCiphertext(), "totp:" + USER))
				.isEqualTo(Base32.decode(enrollment.secret()));
		verify(backupCodes).deleteAllOfUser(USER);
		assertThat(cache.keys()).as("the pending secret is gone").isEmpty();
	}

	@Test
	void setupRejectsWrongCodesButNeverLocksTheUserOut() {
		service.prepareSetup(USER);
		String secret = service.enrollment(USER, "owner@example.com").secret();

		for (int i = 0; i < 10; i++) {
			assertThatThrownBy(() -> service.enable(USER, "00000x")).isInstanceOf(InvalidOtpException.class);
		}
		verify(twoFactors, never()).save(any());

		assertThat(service.enable(USER, currentCode(secret))).hasSize(10);
	}

	/** Whoever leaves the setup and comes back has the first QR code in their app already. */
	@Test
	void aSetupThatWasLeftShowsTheSameSecretAgain() {
		service.prepareSetup(USER);
		var first = service.enrollment(USER, "owner@example.com");

		service.prepareSetup(USER); // signed in again
		assertThat(service.enrollment(USER, "owner@example.com")).isEqualTo(first);
		assertThat(service.startEnrollment(USER, "owner@example.com")).as("Settings too").isEqualTo(first);

		service.forgetSetup(USER);
		service.prepareSetup(USER);
		assertThat(service.enrollment(USER, "owner@example.com").secret()).isNotEqualTo(first.secret());
	}

	@Test
	void aCodeWorksOnceThenIsRejectedAsAReplay() {
		byte[] secret = Totp.newSecret(new java.security.SecureRandom());
		UserTwoFactor row = new UserTwoFactor(USER, cipher.encrypt(secret, "totp:" + USER), NOW, 0);
		when(twoFactors.findForUpdate(USER)).thenReturn(Optional.of(row));
		String code = Totp.codeAt(secret, Totp.stepAt(NOW));

		service.verify(USER, Method.TOTP, code);
		assertThat(row.getLastUsedStep()).isEqualTo(Totp.stepAt(NOW));

		assertThatThrownBy(() -> service.verify(USER, Method.TOTP, code)).isInstanceOf(InvalidOtpException.class);
	}

	@Test
	void backupCodesAreSingleUse() {
		when(twoFactors.existsById(USER)).thenReturn(true);
		when(backupCodes.markUsed(eq(USER), anyString(), any())).thenReturn(1, 0);

		service.verify(USER, Method.BACKUP_CODE, "abcde-fghjk");
		assertThatThrownBy(() -> service.verify(USER, Method.BACKUP_CODE, "ABCDE-FGHJK"))
				.isInstanceOf(InvalidOtpException.class).hasMessageContaining("Each code works once");
		verify(backupCodes, org.mockito.Mockito.times(2)).markUsed(USER, BackupCodes.hash(USER, "ABCDEFGHJK"), NOW);
	}

	@Test
	void theSixthCodeAttemptIsBlockedEvenIfRight() {
		when(twoFactors.findForUpdate(USER)).thenReturn(Optional.empty());
		for (int i = 0; i < 5; i++) {
			assertThatThrownBy(() -> service.verify(USER, Method.TOTP, "000000")).isInstanceOf(InvalidOtpException.class);
		}

		assertThatThrownBy(() -> service.verify(USER, Method.TOTP, "123456"))
				.isInstanceOf(TooManyRequestsException.class);
	}

	@Test
	void requiredTwoFactorCannotBeTurnedOff() {
		assertThatThrownBy(() -> service.disable(USER, "123456"))
				.isInstanceOf(TwoFactorStateException.class)
				.satisfies(ex -> assertThat(((TwoFactorStateException) ex).getCode()).isEqualTo("TWO_FACTOR_REQUIRED"));
	}

	@Test
	void optionalTwoFactorTurnsOffWithACodeAndForgetsTrustedBrowsers() {
		TwoFactorService optional = service(false);
		byte[] secret = Totp.newSecret(new java.security.SecureRandom());
		when(twoFactors.existsById(USER)).thenReturn(true);
		when(twoFactors.findForUpdate(USER))
				.thenReturn(Optional.of(new UserTwoFactor(USER, cipher.encrypt(secret, "totp:" + USER), NOW, 0)));

		optional.disable(USER, Totp.codeAt(secret, Totp.stepAt(NOW)));

		verify(twoFactors).deleteById(USER);
		verify(backupCodes).deleteAllOfUser(USER);
		verify(trustedDevices).forgetAll(USER);
	}

	@Test
	void enablingTwiceIsAConflict() {
		when(twoFactors.existsById(USER)).thenReturn(true);

		assertThatThrownBy(() -> service.enable(USER, "123456"))
				.isInstanceOf(TwoFactorStateException.class);
		verify(backupCodes, never()).markUsed(anyLong(), anyString(), any());
	}

	private static String currentCode(String base32Secret) {
		return Totp.codeAt(Base32.decode(base32Secret), Totp.stepAt(NOW));
	}

	private static byte[] key() {
		byte[] key = new byte[32];
		Arrays.fill(key, (byte) 3);
		return key;
	}
}
