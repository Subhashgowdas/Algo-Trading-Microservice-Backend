package com.algotrade.authservice.service.registration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.algotrade.authservice.entity.Role;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.EmailAlreadyExistsException;
import com.algotrade.authservice.exception.InvalidOtpException;
import com.algotrade.authservice.exception.RegistrationExpiredException;
import com.algotrade.authservice.exception.WeakPasswordException;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.access.AccessService;
import com.algotrade.authservice.service.otp.OtpService;
import com.algotrade.authservice.service.password.PasswordService;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.support.MapCache;

class RegistrationServiceTest {

	private static final String EMAIL = "new@example.com";
	private static final String OWNER = "owner@example.com";
	private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

	private final UserRepository users = mock(UserRepository.class);
	private final OtpService otp = mock(OtpService.class);
	private final PasswordService passwords = mock(PasswordService.class);
	private final AccessService access = mock(AccessService.class);
	private final ConsentService consents = mock(ConsentService.class);
	private final MapCache cache = new MapCache();
	private final RegistrationService service = new RegistrationService(users, otp, passwords, access, consents, cache,
			Clock.fixed(NOW, ZoneOffset.UTC));

	@BeforeEach
	void setUp() {
		Role role = new Role("ROLE_USER", "User", "Trades", java.util.Set.of("broker:read"));
		when(access.signupRole(any())).thenReturn(role);
		when(passwords.hashNew("Plan-before-trade9")).thenReturn("{argon2}hash");
		when(users.save(any(User.class))).thenAnswer(call -> {
			User user = call.getArgument(0);
			user.setId(42L);
			return user;
		});
	}

	@Test
	void aNewEmailWaitsForItsCodeWithTheHashedPassword() {
		service.start(EMAIL, "Plan-before-trade9", null, true);

		verify(otp).sendOtp(EMAIL);
		assertThat(cache.keys()).singleElement().asString().startsWith("auth:reg:pending:").doesNotContain("example");
		assertThat(cache.get(cache.keys().iterator().next()).orElseThrow().toString())
				.contains("{argon2}hash").doesNotContain("Plan-before-trade9");
	}

	@Test
	void anEmailWithAnAccountIsSentToSignInAndNothingElseHappens() {
		when(users.existsByEmailInAnyStatus(OWNER)).thenReturn(true);

		assertThatThrownBy(() -> service.requireNew(OWNER)).isInstanceOf(EmailAlreadyExistsException.class);
		assertThatThrownBy(() -> service.start(OWNER, "Plan-before-trade9", null, false))
				.isInstanceOf(EmailAlreadyExistsException.class).hasMessageContaining("Sign in to continue");

		verifyNoInteractions(otp, passwords);
		assertThat(cache.keys()).isEmpty();
	}

	@Test
	void aNewEmailMaySignUp() {
		assertThatNoException().isThrownBy(() -> service.requireNew(EMAIL));
	}

	@Test
	void theRulesAreCheckedBeforeAnythingIsSent() {
		when(passwords.hashNew("weak")).thenThrow(new WeakPasswordException("Use at least 12 characters."));

		assertThatThrownBy(() -> service.start(EMAIL, "weak", null, false)).isInstanceOf(WeakPasswordException.class);
		verify(otp, never()).sendOtp(anyString());
	}

	@Test
	void theRightCodeCreatesTheAccountAndRecordsConsent() {
		service.start(EMAIL, "Plan-before-trade9", null, true);
		when(otp.verifyOtp(EMAIL, "123456")).thenReturn(true);
		ClientInfo client = new ClientInfo("Firefox", "203.0.113.9");

		User user = service.complete(EMAIL, "123456", client);

		ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
		verify(users).save(saved.capture());
		assertThat(saved.getValue().getPassword()).isEqualTo("{argon2}hash");
		assertThat(saved.getValue().getRoles()).extracting(Role::getCode).containsExactly("ROLE_USER");
		verify(passwords).recordInitial(42L, "{argon2}hash");
		verify(consents).recordSignup(42L, true, NOW, client);
		assertThat(user.getId()).isEqualTo(42L);
		assertThat(cache.keys()).as("pending sign-up removed").isEmpty();
	}

	@Test
	void aWrongCodeCreatesNothing() {
		service.start(EMAIL, "Plan-before-trade9", null, false);

		assertThatThrownBy(() -> service.complete(EMAIL, "000000", ClientInfo.UNKNOWN))
				.isInstanceOf(InvalidOtpException.class);
		verify(users, never()).save(any());
	}

	@Test
	void aCodeWithoutAPendingSignUpHasExpired() {
		when(otp.verifyOtp(EMAIL, "123456")).thenReturn(true);

		assertThatThrownBy(() -> service.complete(EMAIL, "123456", ClientInfo.UNKNOWN))
				.isInstanceOf(RegistrationExpiredException.class);
		verify(consents, never()).recordSignup(anyLong(), anyBoolean(), any(), any());
	}

	@Test
	void resendingWithoutAPendingSignUpOnlyCounts() {
		service.resend(EMAIL);

		verify(otp).throttleRegistrationSend(EMAIL);
		verify(otp, never()).sendOtp(eq(EMAIL));
	}
}
