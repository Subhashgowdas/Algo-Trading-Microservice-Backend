package com.algotrade.authservice.service.password;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.algotrade.authservice.auth.config.PasswordConfig;
import com.algotrade.authservice.entity.PasswordHistoryEntry;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.exception.PasswordReusedException;
import com.algotrade.authservice.repository.PasswordHistoryRepository;
import com.algotrade.authservice.repository.UserRepository;

class PasswordServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

	private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();
	private final UserRepository users = mock(UserRepository.class);
	private final PasswordHistoryRepository history = mock(PasswordHistoryRepository.class);
	private final PasswordService service = new PasswordService(users, history, encoder,
			new PasswordPolicy(new PasswordStrengthService()), Clock.fixed(NOW, ZoneOffset.UTC));

	@Test
	void newHashesAreArgon2idAndOldBcryptHashesStillMatch() {
		assertThat(service.hashNew("Plan-before-trade9")).startsWith("{argon2}$argon2id$");
		String legacy = new BCryptPasswordEncoder().encode("Plan-before-trade9"); // stored without a prefix
		assertThat(encoder.matches("Plan-before-trade9", legacy)).isTrue();
	}

	@Test
	void signingInWithAnOldHashUpgradesIt() {
		User user = user(new BCryptPasswordEncoder().encode("Plan-before-trade9"));

		service.upgradeIfNeeded(user, "Plan-before-trade9");

		assertThat(user.getPassword()).startsWith("{argon2}");
		assertThat(encoder.matches("Plan-before-trade9", user.getPassword())).isTrue();
		verify(users).save(user);
	}

	@Test
	void aCurrentHashIsLeftAlone() {
		User user = user(encoder.encode("Plan-before-trade9"));

		service.upgradeIfNeeded(user, "Plan-before-trade9");

		verify(users, never()).save(any());
	}

	@Test
	void aResetCannotReuseARecentPassword() {
		User user = user(encoder.encode("Current-password-1"));
		when(history.findTop5ByUserIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(List.of(
				new PasswordHistoryEntry(7L, encoder.encode("Older-password-22"), NOW.minusSeconds(86_400))));

		assertThatThrownBy(() -> service.change(user, "Current-password-1")).isInstanceOf(PasswordReusedException.class);
		assertThatThrownBy(() -> service.change(user, "Older-password-22")).isInstanceOf(PasswordReusedException.class);

		service.change(user, "Brand-new-plan-77");
		assertThat(encoder.matches("Brand-new-plan-77", user.getPassword())).isTrue();
		assertThat(user.getPasswordChangedAt()).isEqualTo(NOW);
		verify(history).save(any(PasswordHistoryEntry.class));
		verify(history).keepNewest(7L, PasswordService.HISTORY);
	}

	private static User user(String hash) {
		User user = User.builder().email("owner@example.com").password(hash).build();
		user.setId(7L);
		return user;
	}
}
