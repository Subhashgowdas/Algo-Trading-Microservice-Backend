package com.algotrade.authservice.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.authservice.entiry.RefreshToken;
import com.algotrade.authservice.entiry.User;

import jakarta.persistence.LockModeType;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long>{

	Optional<RefreshToken> findByUserId(Long userId);

	void deleteByUserId(Long userId);

	Optional<RefreshToken> findByTokenHash(String tokenHash);

	/**
	 * Loads a token with a row lock (SELECT ... FOR UPDATE), so two refreshes of the same
	 * token run one after the other instead of racing.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT r FROM RefreshToken r WHERE r.tokenHash = :tokenHash")
	Optional<RefreshToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

	@Modifying
	@Query("UPDATE RefreshToken r SET r.revoked = true WHERE r.user = :user")
	void revokeAllByUser(@Param("user") User user);
}
