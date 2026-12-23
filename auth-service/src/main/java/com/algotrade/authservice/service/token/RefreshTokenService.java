package com.algotrade.authservice.service.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.dto.SessionView;
import com.algotrade.authservice.entity.RefreshToken;
import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.entity.User;
import com.algotrade.authservice.repository.RefreshTokenRepository;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.common.cache.CacheService;

/**
 * Opaque refresh tokens: random, stored only as a SHA-256 hash, rotated on every use.
 *
 * <p>Each login starts a <em>session</em> (a random id). Every token issued by rotating a token of
 * that session carries the same id, so a session is one signed-in browser however often it
 * refreshes; the Sessions page lists them and can end one.
 *
 * <p>Rotation runs in one transaction holding a row lock on the presented token, so two
 * refreshes of the same token are serialised. A token used again within
 * {@code app.auth.refresh-grace} of its rotation (two tabs refreshing at once) is accepted;
 * a rotated token used after that is treated as stolen and every session of the user is
 * revoked. A token ended on purpose (logout, Sessions page, ...) is only rejected: see
 * {@link RevokeReason}.
 *
 * <p>Every session also ends at the first daily cutoff after its login ({@link SessionCutoff}).
 */
@Service
public class RefreshTokenService {

	private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
	private static final String ROTATED_KEY_PREFIX = "auth:rt:rotated:";

	private final RefreshTokenRepository refreshTokenRepository;
	private final UserRepository userRepository;
	private final RefreshTokenGenerator generator;
	private final JwtProperties jwtProperties;
	private final CacheService cacheService;
	private final Duration rotationGrace;
	private final SessionCutoff cutoff;
	private final Clock clock;

	@Autowired
	public RefreshTokenService(RefreshTokenRepository refreshTokenRepository,
			UserRepository userRepository,
			RefreshTokenGenerator generator,
			JwtProperties jwtProperties,
			CacheService cacheService,
			@Value("${app.auth.refresh-grace:10s}") Duration rotationGrace,
			SessionCutoff cutoff) {
		this(refreshTokenRepository, userRepository, generator, jwtProperties, cacheService, rotationGrace,
				cutoff, Clock.systemUTC());
	}

	RefreshTokenService(RefreshTokenRepository refreshTokenRepository, UserRepository userRepository,
			RefreshTokenGenerator generator, JwtProperties jwtProperties, CacheService cacheService,
			Duration rotationGrace, SessionCutoff cutoff, Clock clock) {
		this.refreshTokenRepository = refreshTokenRepository;
		this.userRepository = userRepository;
		this.generator = generator;
		this.jwtProperties = jwtProperties;
		this.cacheService = cacheService;
		this.rotationGrace = rotationGrace;
		this.cutoff = cutoff;
		this.clock = clock;
	}

	/**
	 * A refresh token handed out: the raw value (shown only once) and the session it belongs to.
	 */
	public record IssuedToken(UUID sessionId, String refreshToken) {}

	/** Result of a successful rotation: the user and the replacement token. */
	public record Rotation(User user, IssuedToken token) {}

	/** Login: starts a new session for the user. */
	@Transactional
	public IssuedToken startSession(User user, ClientInfo client) {
		Instant now = clock.instant();
		return issue(user, UUID.randomUUID(), now, client);
	}

	/**
	 * Exchanges a refresh token for a new one in the same session. Empty means the caller must log
	 * in again.
	 */
	@Transactional
	public Optional<Rotation> rotate(String rawToken, ClientInfo client) {
		String tokenHash = hash(rawToken);
		RefreshToken token = refreshTokenRepository.findByTokenHashForUpdate(tokenHash).orElse(null);
		if (token == null || token.getExpiresAt().isBefore(clock.instant())) {
			return Optional.empty();
		}

		// Re-load the user through the repository so blocked or deleted accounts are excluded.
		User user = userRepository.findById(token.getUser().getId()).orElse(null);
		if (user == null || !user.isStatusActive()) {
			if (!token.isRevoked()) {
				token.revoke(RevokeReason.USER_INACTIVE);
				refreshTokenRepository.save(token);
			}
			return Optional.empty();
		}

		if (token.isRevoked()) {
			if (token.getRevokedReason() != RevokeReason.ROTATED) {
				return Optional.empty(); // ended on purpose: the browser must log in again
			}
			if (cacheService.exists(ROTATED_KEY_PREFIX + tokenHash)) {
				// Same token refreshed twice within the grace window, e.g. two tabs at once; unless the
				// session was ended meanwhile (logout-all, password reset, Sessions page).
				if (!refreshTokenRepository.existsBySessionIdAndRevokedFalse(token.getSessionId())) {
					return Optional.empty();
				}
				return Optional.of(new Rotation(user, continueSession(user, token, client)));
			}
			log.warn("Rotated refresh token reused for userId={}; revoking all sessions", user.getId());
			refreshTokenRepository.revokeAllByUser(user, RevokeReason.REUSE_DETECTED);
			return Optional.empty();
		}

		token.revoke(RevokeReason.ROTATED);
		refreshTokenRepository.save(token);
		cacheService.set(ROTATED_KEY_PREFIX + tokenHash, "1", rotationGrace.toMillis(), TimeUnit.MILLISECONDS);

		return Optional.of(new Rotation(user, continueSession(user, token, client)));
	}

	/**
	 * Logout: revokes the token if it is still valid. Never fails and never triggers
	 * reuse detection, so logout always works.
	 */
	@Transactional
	public void revokeIfActive(String rawToken) {
		refreshTokenRepository.findByTokenHash(hash(rawToken))
				.filter(token -> !token.isRevoked())
				.ifPresent(token -> {
					token.revoke(RevokeReason.LOGOUT);
					refreshTokenRepository.save(token);
				});
	}

	/** Revokes every refresh token of the user: logout-all or password reset. */
	@Transactional
	public void revokeAllUserTokens(User user, RevokeReason reason) {
		refreshTokenRepository.revokeAllByUser(user, reason);
	}

	/**
	 * Ends one session of the user. Does nothing when the session is unknown, already ended or
	 * belongs to someone else (the user id is part of the update).
	 *
	 * @return whether a live session was ended
	 */
	@Transactional
	public boolean revokeSession(long userId, UUID sessionId) {
		return refreshTokenRepository.revokeSession(userId, sessionId, RevokeReason.SESSION_ENDED) > 0;
	}

	/** The user's live sessions, most recently used first. */
	@Transactional(readOnly = true)
	public List<SessionView> listSessions(long userId) {
		// Newest first, so the first token seen for a session is its latest use.
		Map<UUID, SessionView> sessions = new LinkedHashMap<>();
		for (RefreshToken token : refreshTokenRepository.findLiveByUserId(userId, clock.instant())) {
			sessions.putIfAbsent(token.getSessionId(), new SessionView(token.getSessionId(),
					token.getSessionStartedAt(), token.getCreatedAt(), token.getExpiresAt(),
					token.getUserAgent(), token.getIpAddress()));
		}
		return List.copyOf(sessions.values());
	}

	private IssuedToken continueSession(User user, RefreshToken previous, ClientInfo client) {
		return issue(user, previous.getSessionId(), previous.getSessionStartedAt(), client);
	}

	private IssuedToken issue(User user, UUID sessionId, Instant sessionStartedAt, ClientInfo client) {
		String rawToken = generator.generate();
		Instant now = clock.instant();

		RefreshToken refreshToken = new RefreshToken();
		refreshToken.setTokenHash(hash(rawToken));
		refreshToken.setUser(user);
		refreshToken.setSessionId(sessionId);
		refreshToken.setSessionStartedAt(sessionStartedAt);
		refreshToken.setUserAgent(client.userAgent());
		refreshToken.setIpAddress(client.ipAddress());
		// Never past the first daily cutoff after the login, however often the session refreshes.
		refreshToken.setExpiresAt(cutoff.cap(sessionStartedAt, now.plus(jwtProperties.getRefreshTokenTtl())));
		refreshToken.setRevoked(false);
		refreshTokenRepository.save(refreshToken);

		return new IssuedToken(sessionId, rawToken);
	}

	static String hash(String raw) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			return HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 not available", e);
		}
	}
}
