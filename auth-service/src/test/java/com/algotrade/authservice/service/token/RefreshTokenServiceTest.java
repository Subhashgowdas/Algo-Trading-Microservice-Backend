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
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.dto.SessionView;
import com.algotrade.authservice.entity.RefreshToken;
import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.repository.RefreshTokenRepository;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.common.cache.CacheService;

/** Auth review H2: refresh rotation, the parallel-tab grace window and reuse detection. */
class RefreshTokenServiceTest {

	private static final String RAW = "presented-token";
	private static final String HASH = RefreshTokenService.hash(RAW);
	private static final String ROTATED_MARKER = "auth:rt:rotated:" + HASH;
	private static final UUID SESSION = UUID.fromString("3f2504e0-4f89-41d3-9a0c-0305e82c3301");
	private static final Instant STARTED = Instant.parse("2026-12-01T09:00:00Z");
	private static final ClientInfo CLIENT = new ClientInfo("Mozilla/5.0 Test", "203.0.113.9");

	private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);
	private final UserRepository users = mock(UserRepository.class);
	private final RefreshTokenGenerator generator = mock(RefreshTokenGenerator.class);
	private final CacheService cache = mock(CacheService.class);
	private RefreshTokenService service;
	private User user;

	@BeforeEach
	void setUp() {
		service = new RefreshTokenService(tokens, users, generator, new JwtProperties(), cache, Duration.ofSeconds(10),
				SessionCutoff.none());
		user = User.builder().email("owner@example.com").password("hash").build();
		user.setId(7L);
		when(users.findById(7L)).thenReturn(Optional.of(user));
		when(generator.generate()).thenReturn("new-token");
	}

	@Test
	void validTokenIsRevokedMarkedAndReplaced() {
		RefreshToken token = storedToken(false, Instant.now().plusSeconds(3600));

		Optional<RefreshTokenService.Rotation> rotation = service.rotate(RAW, CLIENT);

		assertThat(rotation).isPresent();
		assertThat(rotation.get().token().refreshToken()).isEqualTo("new-token");
		assertThat(token.isRevoked()).isTrue();
		verify(cache).set(eq(ROTATED_MARKER), any(), eq(10_000L), eq(TimeUnit.MILLISECONDS));
		verify(tokens, never()).revokeAllByUser(any(), any());
	}

	@Test
	void secondRefreshWithinGraceWindowSucceedsWithoutLoggingOut() {
		storedToken(true, Instant.now().plusSeconds(3600));
		when(cache.exists(ROTATED_MARKER)).thenReturn(true);
		when(tokens.existsBySessionIdAndRevokedFalse(SESSION)).thenReturn(true);

		assertThat(service.rotate(RAW, CLIENT)).isPresent();
		verify(tokens, never()).revokeAllByUser(any(), any());
	}

	@Test
	void graceWindowDoesNotRestartASessionEndedMeanwhile() {
		storedToken(true, Instant.now().plusSeconds(3600));
		when(cache.exists(ROTATED_MARKER)).thenReturn(true);
		when(tokens.existsBySessionIdAndRevokedFalse(SESSION)).thenReturn(false); // e.g. password reset

		assertThat(service.rotate(RAW, CLIENT)).isEmpty();
		verify(generator, never()).generate();
		verify(tokens, never()).revokeAllByUser(any(), any());
	}

	@Test
	void reuseAfterGraceWindowRevokesEverySession() {
		storedToken(true, Instant.now().plusSeconds(3600));
		when(cache.exists(ROTATED_MARKER)).thenReturn(false);

		assertThat(service.rotate(RAW, CLIENT)).isEmpty();
		verify(tokens).revokeAllByUser(user, RevokeReason.REUSE_DETECTED);
	}

	@Test
	void tokenEndedOnPurposeIsRejectedWithoutLoggingOutEverywhere() {
		for (RevokeReason reason : new RevokeReason[] { RevokeReason.LOGOUT, RevokeReason.SESSION_ENDED,
				RevokeReason.LOGOUT_ALL, RevokeReason.PASSWORD_RESET, RevokeReason.REUSE_DETECTED }) {
			RefreshToken token = storedToken(false, Instant.now().plusSeconds(3600));
			token.revoke(reason);

			assertThat(service.rotate(RAW, CLIENT)).as(reason.name()).isEmpty();
		}
		verify(tokens, never()).revokeAllByUser(any(), any());
		verify(generator, never()).generate();
	}

	@Test
	void logoutAndRotationRecordWhyTheTokenStopped() {
		RefreshToken token = storedToken(false, Instant.now().plusSeconds(3600));
		service.rotate(RAW, CLIENT);
		assertThat(token.getRevokedReason()).isEqualTo(RevokeReason.ROTATED);

		RefreshToken other = new RefreshToken();
		when(tokens.findByTokenHash(HASH)).thenReturn(Optional.of(other));
		service.revokeIfActive(RAW);
		assertThat(other.getRevokedReason()).isEqualTo(RevokeReason.LOGOUT);
	}

	@Test
	void expiredTokenIsRejected() {
		storedToken(false, Instant.now().minusSeconds(1));

		assertThat(service.rotate(RAW, CLIENT)).isEmpty();
		verify(generator, never()).generate();
	}

	@Test
	void unknownTokenIsRejected() {
		when(tokens.findByTokenHashForUpdate(HASH)).thenReturn(Optional.empty());

		assertThat(service.rotate(RAW, CLIENT)).isEmpty();
	}

	@Test
	void tokenOfBlockedOrDeletedUserIsRevokedAndRejected() {
		RefreshToken token = storedToken(false, Instant.now().plusSeconds(3600));
		when(users.findById(7L)).thenReturn(Optional.empty());

		assertThat(service.rotate(RAW, CLIENT)).isEmpty();
		assertThat(token.isRevoked()).isTrue();
	}

	@Test
	void logoutWithUnknownTokenDoesNothingAndDoesNotFail() {
		when(tokens.findByTokenHash(HASH)).thenReturn(Optional.empty());

		service.revokeIfActive(RAW);

		verify(tokens, never()).save(any());
		verify(tokens, never()).revokeAllByUser(any(), any());
	}

	@Test
	void rotationKeepsTheSessionAndRecordsTheCurrentBrowser() {
		storedToken(false, Instant.now().plusSeconds(3600));
		ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);

		RefreshTokenService.Rotation rotation = service.rotate(RAW, CLIENT).orElseThrow();

		assertThat(rotation.token().sessionId()).isEqualTo(SESSION);
		verify(tokens, org.mockito.Mockito.times(2)).save(saved.capture());
		RefreshToken replacement = saved.getAllValues().get(1);
		assertThat(replacement.getSessionId()).isEqualTo(SESSION);
		assertThat(replacement.getSessionStartedAt()).isEqualTo(STARTED);
		assertThat(replacement.getUserAgent()).isEqualTo("Mozilla/5.0 Test");
		assertThat(replacement.getIpAddress()).isEqualTo("203.0.113.9");
	}

	@Test
	void loginStartsANewSession() {
		ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);

		RefreshTokenService.IssuedToken issued = service.startSession(user, CLIENT);

		verify(tokens).save(saved.capture());
		assertThat(issued.refreshToken()).isEqualTo("new-token");
		assertThat(saved.getValue().getSessionId()).isEqualTo(issued.sessionId());
		assertThat(saved.getValue().getSessionStartedAt()).isNotNull();
		assertThat(saved.getValue().getTokenHash()).isEqualTo(RefreshTokenService.hash("new-token"));
	}

	@Test
	void sessionListShowsEachSessionOnceWithItsLatestUse() {
		UUID other = UUID.fromString("9a3b1c5e-0000-4000-8000-000000000002");
		when(tokens.findLiveByUserId(eq(7L), any())).thenReturn(List.of(
				live(SESSION, "2026-12-07T10:00:00Z", "Chrome"),
				live(other, "2026-12-07T09:00:00Z", "Firefox"),
				live(SESSION, "2026-12-07T09:59:59Z", "Chrome (grace copy)")));

		List<SessionView> sessions = service.listSessions(7L);

		assertThat(sessions).extracting(SessionView::sessionId).containsExactly(SESSION, other);
		assertThat(sessions.get(0).lastUsedAt()).isEqualTo(Instant.parse("2026-12-07T10:00:00Z"));
		assertThat(sessions.get(0).userAgent()).isEqualTo("Chrome");
		assertThat(sessions.get(0).startedAt()).isEqualTo(STARTED);
	}

	@Test
	void endingASessionIsScopedToTheUser() {
		when(tokens.revokeSession(7L, SESSION, RevokeReason.SESSION_ENDED)).thenReturn(1);

		assertThat(service.revokeSession(7L, SESSION)).isTrue();
		assertThat(service.revokeSession(8L, SESSION)).isFalse();
	}

	@Test
	void hashMatchesTheFormatAlreadyStoredInTheDatabase() {
		// Lower-case hex SHA-256, 64 chars: existing rows must keep matching after this change.
		assertThat(RefreshTokenService.hash("abc"))
				.isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
	}

	private RefreshToken live(UUID session, String createdAt, String userAgent) {
		RefreshToken token = new RefreshToken();
		token.setSessionId(session);
		token.setSessionStartedAt(STARTED);
		token.setCreatedAt(Instant.parse(createdAt));
		token.setExpiresAt(Instant.parse(createdAt).plus(Duration.ofDays(7)));
		token.setUserAgent(userAgent);
		return token;
	}

	private RefreshToken storedToken(boolean revoked, Instant expiry) {
		RefreshToken token = new RefreshToken();
		token.setTokenHash(HASH);
		token.setUser(user);
		if (revoked) {
			token.revoke(RevokeReason.ROTATED);
		}
		token.setExpiresAt(expiry);
		token.setSessionId(SESSION);
		token.setSessionStartedAt(STARTED);
		when(tokens.findByTokenHashForUpdate(HASH)).thenReturn(Optional.of(token));
		return token;
	}
}
