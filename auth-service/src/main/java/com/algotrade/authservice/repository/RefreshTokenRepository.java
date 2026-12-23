package com.algotrade.authservice.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.authservice.entity.RefreshToken;
import com.algotrade.authservice.entity.RevokeReason;
import com.algotrade.authservice.entity.User;

import jakarta.persistence.LockModeType;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

	Optional<RefreshToken> findByTokenHash(String tokenHash);

	/**
	 * Loads a token with a row lock (SELECT ... FOR UPDATE), so two refreshes of the same
	 * token run one after the other instead of racing.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT r FROM RefreshToken r WHERE r.tokenHash = :tokenHash")
	Optional<RefreshToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

	/**
	 * Whether the session still has a live token. A token rotated a moment ago is accepted again
	 * (parallel tabs) only while this holds: logout-all, a password reset or the Sessions page end
	 * the session inside the grace window too.
	 */
	boolean existsBySessionIdAndRevokedFalse(UUID sessionId);

	/** Live tokens of the user, newest first: one or more per signed-in session. */
	@Query("SELECT r FROM RefreshToken r WHERE r.user.id = :userId AND r.revoked = false AND r.expiresAt > :now"
			+ " ORDER BY r.createdAt DESC")
	List<RefreshToken> findLiveByUserId(@Param("userId") long userId, @Param("now") Instant now);

	/** Ends one session of the user (Sessions page, BFF logout of one browser). */
	@Modifying
	@Query("UPDATE RefreshToken r SET r.revoked = true, r.revokedReason = :reason"
			+ " WHERE r.user.id = :userId AND r.sessionId = :sessionId AND r.revoked = false")
	int revokeSession(@Param("userId") long userId, @Param("sessionId") UUID sessionId,
			@Param("reason") RevokeReason reason);

	/** Revokes every live token of the user (logout everywhere, reuse detection). */
	@Modifying
	@Query("UPDATE RefreshToken r SET r.revoked = true, r.revokedReason = :reason"
			+ " WHERE r.user = :user AND r.revoked = false")
	int revokeAllByUser(@Param("user") User user, @Param("reason") RevokeReason reason);
}
