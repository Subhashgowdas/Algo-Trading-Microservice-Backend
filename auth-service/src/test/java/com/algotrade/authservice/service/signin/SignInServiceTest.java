package com.algotrade.authservice.service.signin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.AccountLockedException;
import com.algotrade.authservice.exception.ChallengeExpiredException;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.LoginFailedException;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.security.PasswordVerifier;
import com.algotrade.authservice.service.password.PasswordService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService;
import com.algotrade.authservice.service.ratelimit.AbuseProtectionService.LoginFailure;
import com.algotrade.authservice.service.signin.SignInService.ChallengeIssued;
import com.algotrade.authservice.service.signin.SignInService.SignedIn;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.service.twofactor.LoginChallenges;
import com.algotrade.authservice.service.twofactor.LoginChallenges.Challenge;
import com.algotrade.authservice.service.twofactor.LoginChallenges.Purpose;
import com.algotrade.authservice.service.twofactor.TrustedDeviceService;
import com.algotrade.authservice.service.twofactor.TwoFactorService;
import com.algotrade.authservice.service.twofactor.TwoFactorService.Method;

class SignInServiceTest {

	private static final String EMAIL = "owner@example.com";
	private static final String IP = "203.0.113.9";
	private static final Instant ISSUED = Instant.parse("2026-12-27T00:00:00Z");
	private static final Instant LATER = Instant.parse("2030-01-01T00:00:00Z");

	private final UserRepository users = mock(UserRepository.class);
	private final PasswordVerifier verifier = mock(PasswordVerifier.class);
	private final PasswordService passwords = mock(PasswordService.class);
	private final AbuseProtectionService abuse = mock(AbuseProtectionService.class);
	private final TwoFactorService twoFactor = mock(TwoFactorService.class);
	private final TrustedDeviceService trusted = mock(TrustedDeviceService.class);
	private final LoginChallenges challenges = mock(LoginChallenges.class);
	private final SignInService service = new SignInService(users, verifier, passwords, abuse, twoFactor, trusted,
			challenges);
	private User user;

	@BeforeEach
	void setUp() {
		user = User.builder().email(EMAIL).password("hash").build();
		user.setId(7L);
		when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user));
		when(users.findById(7L)).thenReturn(Optional.of(user));
		when(verifier.matches("right", "hash")).thenReturn(true);
		when(challenges.create(eq(7L), any())).thenReturn(new LoginChallenges.Issued("challenge", LATER));
	}

	@Test
	void unknownEmailStillPaysForAPasswordCheckAndCountsAFailure() {
		when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());
		when(abuse.recordLoginFailure("nobody@example.com", IP)).thenReturn(new LoginFailure(false, null, Duration.ZERO));

		assertThatThrownBy(() -> service.password("nobody@example.com", "right", null, IP))
				.isInstanceOf(LoginFailedException.class);
		verify(verifier).matches(eq("right"), isNull());
	}

	@Test
	void wrongPasswordCarriesTheAttemptsLeft() {
		when(abuse.recordLoginFailure(EMAIL, IP)).thenReturn(new LoginFailure(false, 2, Duration.ZERO));

		assertThatThrownBy(() -> service.password(EMAIL, "wrong", null, IP))
				.isInstanceOf(LoginFailedException.class)
				.satisfies(ex -> assertThat(((LoginFailedException) ex).getAttemptsLeft()).isEqualTo(2));
	}

	@Test
	void theLastWrongPasswordLocksTheAccount() {
		when(abuse.recordLoginFailure(EMAIL, IP)).thenReturn(new LoginFailure(true, 0, Duration.ofMinutes(15)));

		assertThatThrownBy(() -> service.password(EMAIL, "wrong", null, IP)).isInstanceOf(AccountLockedException.class);
	}

	@Test
	void anAuthenticatorMeansACodeIsNeeded() {
		when(twoFactor.isEnabled(7L)).thenReturn(true);

		assertThat(service.password(EMAIL, "right", null, IP))
				.isEqualTo(new ChallengeIssued(Purpose.VERIFY, "challenge", LATER));
		verify(abuse).recordLoginSuccess(EMAIL, IP);
		verify(passwords).upgradeIfNeeded(user, "right");
	}

	@Test
	void aTrustedBrowserSkipsTheCode() {
		when(twoFactor.isEnabled(7L)).thenReturn(true);
		when(trusted.isTrusted(7L, "trust")).thenReturn(true);

		assertThat(service.password(EMAIL, "right", "trust", IP)).isEqualTo(new SignedIn(user, null));
		verify(challenges, never()).create(any(Long.class), any());
	}

	@Test
	void noAuthenticatorWhereOneIsRequiredMeansSetupFirst() {
		when(twoFactor.isRequired()).thenReturn(true);

		assertThat(service.password(EMAIL, "right", null, IP))
				.isEqualTo(new ChallengeIssued(Purpose.SETUP, "challenge", LATER));
	}

	@Test
	void noAuthenticatorWhereItIsOptionalSignsIn() {
		assertThat(service.password(EMAIL, "right", null, IP)).isEqualTo(new SignedIn(user, null));
	}

	@Test
	void aRightCodeConsumesTheChallengeAndCanTrustTheBrowser() {
		when(challenges.find("challenge")).thenReturn(Optional.of(new Challenge(7, Purpose.VERIFY, ISSUED, LATER)));
		TrustedDeviceService.Issued trust = new TrustedDeviceService.Issued("trust", LATER);
		when(trusted.trust(eq(7L), any())).thenReturn(trust);

		SignedIn signedIn = service.verify("challenge", Method.TOTP, "123456", true, ClientInfo.UNKNOWN);

		assertThat(signedIn).isEqualTo(new SignedIn(user, trust));
		verify(twoFactor).verify(7L, Method.TOTP, "123456");
		verify(challenges).consume("challenge");
	}

	@Test
	void aSetupChallengeCannotBeUsedToSkipTheCode() {
		when(challenges.find("challenge")).thenReturn(Optional.of(new Challenge(7, Purpose.SETUP, ISSUED, LATER)));

		assertThatThrownBy(() -> service.verify("challenge", Method.TOTP, "123456", false, ClientInfo.UNKNOWN))
				.isInstanceOf(ChallengeExpiredException.class);
		verify(twoFactor, never()).verify(any(Long.class), any(), anyString());
	}

	@Test
	void tooManyWrongCodesEndTheSignInAttempt() {
		when(challenges.find("challenge")).thenReturn(Optional.of(new Challenge(7, Purpose.VERIFY, ISSUED, LATER)));
		doThrow(new TooManyRequestsException("Too many", Duration.ofMinutes(15)))
				.when(twoFactor).verify(7L, Method.TOTP, "000000");

		assertThatThrownBy(() -> service.verify("challenge", Method.TOTP, "000000", false, ClientInfo.UNKNOWN))
				.isInstanceOf(TooManyRequestsException.class);
		verify(challenges).consume("challenge");
	}

	@Test
	void setupHasItsSecretBeforeThePageAsksForIt() {
		when(twoFactor.isRequired()).thenReturn(true);

		service.password(EMAIL, "right", null, IP);

		verify(twoFactor).prepareSetup(7L);
	}

	@Test
	void aWrongCodeDuringSetupLeavesTheStepOpen() {
		when(challenges.find("challenge")).thenReturn(Optional.of(new Challenge(7, Purpose.SETUP, ISSUED, LATER)));
		when(twoFactor.enable(7L, "000000")).thenThrow(new InvalidOtpException("wrong"));

		assertThatThrownBy(() -> service.confirmSetup("challenge", "000000", false, ClientInfo.UNKNOWN))
				.isInstanceOf(InvalidOtpException.class);
		verify(challenges, never()).consume(anyString());
	}

	@Test
	void setupFinishedInAnotherTabMeansSigningInAgain() {
		when(challenges.find("challenge")).thenReturn(Optional.of(new Challenge(7, Purpose.SETUP, ISSUED, LATER)));
		when(twoFactor.isEnabled(7L)).thenReturn(true);

		assertThatThrownBy(() -> service.setup("challenge")).isInstanceOf(ChallengeExpiredException.class);
	}

	@Test
	void aStepFromBeforeAPasswordChangeIsWorthNothing() {
		when(challenges.find("challenge")).thenReturn(Optional.of(new Challenge(7, Purpose.SETUP, ISSUED, LATER)));
		user.setPasswordChangedAt(ISSUED.plusSeconds(1));

		assertThatThrownBy(() -> service.setup("challenge")).isInstanceOf(ChallengeExpiredException.class);
		assertThatThrownBy(() -> service.confirmSetup("challenge", "123456", false, ClientInfo.UNKNOWN))
				.isInstanceOf(ChallengeExpiredException.class);
		verify(twoFactor, never()).enable(any(Long.class), anyString());
	}
}
