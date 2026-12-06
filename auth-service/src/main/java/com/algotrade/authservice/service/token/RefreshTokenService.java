package com.algotrade.authservice.service.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.algotrade.authservice.entiry.RefreshToken;
import com.algotrade.authservice.entiry.User;
import com.algotrade.authservice.repository.RefreshTokenRepository;
import com.algotrade.authservice.repository.UserRepository;
import com.algotrade.authservice.service.jwt.JwtService;
import com.algotrade.common.cache.CacheService;

/**
 * Opaque refresh tokens: random, stored only as a SHA-256 hash, rotated on every use.
 *
 * <p>Rotation runs in one transaction holding a row lock on the presented token, so two
 * refreshes of the same token are serialised. A token used again within
 * {@code app.auth.refresh-grace} of its rotation (two tabs refreshing at once) is accepted;
 * a revoked token used after that is treated as stolen and every session of the user is
 * revoked.
 */
@Service
public class RefreshTokenService {

	private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
	private static final String ROTATED_KEY_PREFIX = "auth:rt:rotated:";

	private final RefreshTokenRepository refreshTokenRepository;
	private final UserRepository userRepository;
	private final JwtService jwtService;
	private final JwtProperties jwtProperties;
	private final CacheService cacheService;
	private final Duration rotationGrace;

	public RefreshTokenService(RefreshTokenRepository refreshTokenRepository,
			UserRepository userRepository,
			JwtService jwtService,
			JwtProperties jwtProperties,
			CacheService cacheService,
			@Value("${app.auth.refresh-grace:10s}") Duration rotationGrace) {
		this.refreshTokenRepository = refreshTokenRepository;
		this.userRepository = userRepository;
		this.jwtService = jwtService;
		this.jwtProperties = jwtProperties;
		this.cacheService = cacheService;
		this.rotationGrace = rotationGrace;
	}

	/** Result of a successful rotation: the user and the new raw refresh token. */
	public record Rotation(User user, String refreshToken) {}

	/**
	 * Creates a new refresh token for the user and returns the raw value (shown only once).
	 */
	@Transactional
	public String createRefreshToken(User user) {
		String rawToken = jwtService.generateRefreshToken();

		RefreshToken refreshToken = new RefreshToken();
		refreshToken.setTokenHash(hash(rawToken));
		refreshToken.setUser(user);
		refreshToken.setExpiryDate(Instant.now().plus(
				jwtProperties.getRefreshTokenLifetimeSeconds(), ChronoUnit.SECONDS));
		refreshToken.setRevoked(false);
		refreshTokenRepository.save(refreshToken);

		return rawToken;
	}

	/**
	 * Exchanges a refresh token for a new one. Empty means the caller must log in again.
	 */
	@Transactional
	public Optional<Rotation> rotate(String rawToken) {
		String tokenHash = hash(rawToken);
		RefreshToken token = refreshTokenRepository.findByTokenHashForUpdate(tokenHash).orElse(null);
		if (token == null || token.getExpiryDate().isBefore(Instant.now())) {
			return Optional.empty();
		}

		// Re-load the user through the repository so blocked or deleted accounts are excluded.
		User user = userRepository.findById(token.getUser().getId()).orElse(null);
		if (user == null || !user.isStatusActive()) {
			token.setRevoked(true);
			refreshTokenRepository.save(token);
			return Optional.empty();
		}

		if (token.isRevoked()) {
			if (cacheService.exists(ROTATED_KEY_PREFIX + tokenHash)) {
				// Same token refreshed twice within the grace window, e.g. two tabs at once.
				return Optional.of(new Rotation(user, createRefreshToken(user)));
			}
			log.warn("Revoked refresh token reused for userId={}; revoking all sessions", user.getId());
			refreshTokenRepository.revokeAllByUser(user);
			return Optional.empty();
		}

		token.setRevoked(true);
		refreshTokenRepository.save(token);
		cacheService.set(ROTATED_KEY_PREFIX + tokenHash, "1", rotationGrace.toMillis(), TimeUnit.MILLISECONDS);

		return Optional.of(new Rotation(user, createRefreshToken(user)));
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
					token.setRevoked(true);
					refreshTokenRepository.save(token);
				});
	}

	/** Revokes every refresh token of the user, e.g. on password reset or logout-all. */
	@Transactional
	public void revokeAllUserTokens(User user) {
		refreshTokenRepository.revokeAllByUser(user);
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
