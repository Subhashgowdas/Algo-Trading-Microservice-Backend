package com.algotrade.authservice.service.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.ResetTokenExpiredException;
import com.algotrade.authservice.exception.WeakPasswordException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.email.AccountEmails;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.token.RefreshTokenService;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;
import com.algotrade.authservice.service.twofactor.TwoFactorService;
import com.algotrade.authservice.support.MapCache;

class PasswordResetServiceTest {

	private static final String EMAIL = "owner@example.com";
	private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

	private final UserRepository users = mock(UserRepository.class);
	private final OtpService otp = mock(OtpService.class);
	private final PasswordService passwords = mock(PasswordService.class);
	private final RefreshTokenService refreshTokens = mock(RefreshTokenService.class);
	private final TrustedDeviceService trusted = mock(TrustedDeviceService.class);
	private final TwoFactorService twoFactor = mock(TwoFactorService.class);
	private final AbuseProtectionService abuse = mock(AbuseProtectionService.class);
	private final AccountEmails emails = mock(AccountEmails.class);
	private final MapCache cache = new MapCache();
	private final PasswordResetService service = new PasswordResetService(users, otp, passwords, refreshTokens, trusted, twoFactor,
			abuse, emails, cache, Clock.fixed(NOW, ZoneOffset.UTC));
	private User user;

	@BeforeEach
	void setUp() {
		user = User.builder().email(EMAIL).password("hash").build();
		user.setId(7L);
		when(users.existsByEmail(EMAIL)).thenReturn(true);
		when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user));
		when(users.findById(7L)).thenReturn(Optional.of(user));
	}

	@Test
	void anUnknownEmailIsCountedButSentNothing() {
		service.requestCode("nobody@example.com");

		verify(otp).throttleResetSend("nobody@example.com");
		verify(otp, never()).sendResetToken(anyString());
	}

	@Test
	void theRightCodeGivesAShortLivedTokenStoredOnlyAsAHash() {
		when(otp.verifyResetToken(EMAIL, "123456")).thenReturn(true);

		PasswordResetService.ResetToken token = service.verifyCode(EMAIL, "123456");

		assertThat(token.expiresAt()).isEqualTo(NOW.plusSeconds(15 * 60));
		assertThat(cache.keys()).singleElement().asString().startsWith("auth:reset:tk:").doesNotContain(token.token());
	}

	@Test
	void aWrongCodeGivesNoToken() {
		assertThatThrownBy(() -> service.verifyCode(EMAIL, "000000")).isInstanceOf(InvalidOtpException.class);
		assertThat(cache.keys()).isEmpty();
	}

	@Test
	void resettingSignsOutEverywhereForgetsBrowsersAndEmailsTheOwner() {
		when(otp.verifyResetToken(EMAIL, "123456")).thenReturn(true);
		String token = service.verifyCode(EMAIL, "123456").token();

		service.reset(token, "Plan-before-trade9", "203.0.113.9");

		verify(passwords).change(user, "Plan-before-trade9");
		verify(refreshTokens).revokeAllUserTokens(user, RevokeReason.PASSWORD_RESET);
		verify(trusted).forgetAll(7L);
		verify(twoFactor).forgetSetup(7L);
		verify(abuse).recordLoginSuccess(EMAIL, "203.0.113.9");
		verify(emails).passwordChanged(EMAIL);
		assertThatThrownBy(() -> service.reset(token, "Another-plan-42", "203.0.113.9"))
				.as("used once").isInstanceOf(ResetTokenExpiredException.class);
	}

	@Test
	void aRejectedPasswordKeepsTheTokenForAnotherTry() {
		when(otp.verifyResetToken(EMAIL, "123456")).thenReturn(true);
		String token = service.verifyCode(EMAIL, "123456").token();
		doThrow(new WeakPasswordException("Use at least 12 characters.")).when(passwords).change(user, "short");

		assertThatThrownBy(() -> service.reset(token, "short", "203.0.113.9")).isInstanceOf(WeakPasswordException.class);

		assertThat(cache.keys()).hasSize(1);
		verify(refreshTokens, never()).revokeAllUserTokens(any(), any());
	}

	@Test
	void anUnknownTokenHasExpired() {
		assertThatThrownBy(() -> service.reset("unknown", "Plan-before-trade9", "203.0.113.9"))
				.isInstanceOf(ResetTokenExpiredException.class);
		assertThatThrownBy(() -> service.reset("not a token", "Plan-before-trade9", "203.0.113.9"))
				.isInstanceOf(ResetTokenExpiredException.class);
	}
}
