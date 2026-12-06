package com.algotrade.authservice.service.token;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.entiry.RefreshToken;
import com.algotrade.authservice.entiry.User;
import com.algotrade.authservice.repository.RefreshTokenRepository;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.jwt.JwtService;
import com.algotrade.common.cache.CacheService;

/** Auth review H2: refresh rotation, the parallel-tab grace window and reuse detection. */
class RefreshTokenServiceTest {

	private static final String RAW = "presented-token";
	private static final String HASH = RefreshTokenService.hash(RAW);
	private static final String ROTATED_MARKER = "auth:rt:rotated:" + HASH;

	private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);
	private final UserRepository users = mock(UserRepository.class);
	private final JwtService jwtService = mock(JwtService.class);
	private final CacheService cache = mock(CacheService.class);
	private RefreshTokenService service;
	private User user;

	@BeforeEach
	void setUp() {
		service = new RefreshTokenService(tokens, users, jwtService, new JwtProperties(), cache, Duration.ofSeconds(10));
		user = User.builder().email("owner@example.com").password("hash").role("ROLE_USER").build();
		user.setId(7L);
		when(users.findById(7L)).thenReturn(Optional.of(user));
		when(jwtService.generateRefreshToken()).thenReturn("new-token");
	}

	@Test
	void validTokenIsRevokedMarkedAndReplaced() {
		RefreshToken token = storedToken(false, Instant.now().plusSeconds(3600));

		Optional<RefreshTokenService.Rotation> rotation = service.rotate(RAW);

		assertThat(rotation).isPresent();
		assertThat(rotation.get().refreshToken()).isEqualTo("new-token");
		assertThat(token.isRevoked()).isTrue();
		verify(cache).set(eq(ROTATED_MARKER), any(), eq(10_000L), eq(TimeUnit.MILLISECONDS));
		verify(tokens, never()).revokeAllByUser(any());
	}

	@Test
	void secondRefreshWithinGraceWindowSucceedsWithoutLoggingOut() {
		storedToken(true, Instant.now().plusSeconds(3600));
		when(cache.exists(ROTATED_MARKER)).thenReturn(true);

		assertThat(service.rotate(RAW)).isPresent();
		verify(tokens, never()).revokeAllByUser(any());
	}

	@Test
	void reuseAfterGraceWindowRevokesEverySession() {
		storedToken(true, Instant.now().plusSeconds(3600));
		when(cache.exists(ROTATED_MARKER)).thenReturn(false);

		assertThat(service.rotate(RAW)).isEmpty();
		verify(tokens).revokeAllByUser(user);
	}

	@Test
	void expiredTokenIsRejected() {
		storedToken(false, Instant.now().minusSeconds(1));

		assertThat(service.rotate(RAW)).isEmpty();
		verify(jwtService, never()).generateRefreshToken();
	}

	@Test
	void unknownTokenIsRejected() {
		when(tokens.findByTokenHashForUpdate(HASH)).thenReturn(Optional.empty());

		assertThat(service.rotate(RAW)).isEmpty();
	}

	@Test
	void tokenOfBlockedOrDeletedUserIsRevokedAndRejected() {
		RefreshToken token = storedToken(false, Instant.now().plusSeconds(3600));
		when(users.findById(7L)).thenReturn(Optional.empty());

		assertThat(service.rotate(RAW)).isEmpty();
		assertThat(token.isRevoked()).isTrue();
	}

	@Test
	void logoutWithUnknownTokenDoesNothingAndDoesNotFail() {
		when(tokens.findByTokenHash(HASH)).thenReturn(Optional.empty());

		service.revokeIfActive(RAW);

		verify(tokens, never()).save(any());
		verify(tokens, never()).revokeAllByUser(any());
	}

	@Test
	void hashMatchesTheFormatAlreadyStoredInTheDatabase() {
		// Lower-case hex SHA-256, 64 chars: existing rows must keep matching after this change.
		assertThat(RefreshTokenService.hash("abc"))
				.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	private RefreshToken storedToken(boolean revoked, Instant expiry) {
		RefreshToken token = new RefreshToken();
		token.setTokenHash(HASH);
		token.setUser(user);
		token.setRevoked(revoked);
		token.setExpiryDate(expiry);
		when(tokens.findByTokenHashForUpdate(HASH)).thenReturn(Optional.of(token));
		return token;
	}
}
