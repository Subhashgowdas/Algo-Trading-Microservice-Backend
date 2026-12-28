package com.algotrade.authservice.repository;

import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.authservice.entity.TrustedDevice;

public interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, Long> {

	Optional<TrustedDevice> findByTokenHash(String tokenHash);

	@Query("SELECT COUNT(d) FROM TrustedDevice d WHERE d.userId = :userId AND d.revoked = false AND d.expiresAt > :now")
	long countLive(@Param("userId") long userId, @Param("now") Instant now);

	/** "Forget trusted browsers", a password reset, or two-factor turned off. */
	@Modifying
	@Query("UPDATE TrustedDevice d SET d.revoked = true WHERE d.userId = :userId AND d.revoked = false")
	int revokeAllOfUser(@Param("userId") long userId);
}
