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
	private final SecretCipher cipher = new SecretCipher(key());
	private TwoFactorService service;

	@BeforeEach
	void setUp() {
		service = service(true);
	}

	private TwoFactorService service(boolean required) {
		TwoFactorProperties properties = new TwoFactorProperties(required, "AlgoTrade", Duration.ofMinutes(10),
				Duration.ofDays(30), 10, null, 5, Duration.ofMinutes(15));
		return new TwoFactorService(twoFactors, backupCodes, trustedDevices, cipher, rateLimiter, new MapCache(),
				properties, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	@Test
	void setupShowsTheSecretAndEnablesOnTheRightCode() {
		String pending = service.newPendingSecret(USER);
		var enrollment = service.enrollment(USER, pending, "owner@example.com");
		assertThat(enrollment.otpauthUri()).contains("secret=" + enrollment.secret()).contains("AlgoTrade:owner");

		List<String> codes = service.enable(USER, pending, currentCode(enrollment.secret()));

		assertThat(codes).hasSize(10).doesNotHaveDuplicates();
		ArgumentCaptor<UserTwoFactor> saved = ArgumentCaptor.forClass(UserTwoFactor.class);
		verify(twoFactors).save(saved.capture());
		assertThat(saved.getValue().getSecretCiphertext()).doesNotContain(enrollment.secret());
		assertThat(cipher.decrypt(saved.getValue().getSecretCiphertext(), "totp:" + USER))
				.isEqualTo(Base32.decode(enrollment.secret()));
		verify(backupCodes).deleteAllOfUser(USER);
	}

	@Test
	void setupRejectsAWrongCode() {
		String pending = service.newPendingSecret(USER);

		assertThatThrownBy(() -> service.enable(USER, pending, "000000")).isInstanceOf(InvalidOtpException.class);
		verify(twoFactors, never()).save(any());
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

		assertThatThrownBy(() -> service.enable(USER, service.newPendingSecret(USER), "123456"))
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
