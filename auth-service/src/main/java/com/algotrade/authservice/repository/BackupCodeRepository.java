package com.algotrade.authservice.repository;

import java.time.Instant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.authservice.entity.BackupCode;

public interface BackupCodeRepository extends JpaRepository<BackupCode, Long> {

	long countByUserIdAndUsedAtIsNull(long userId);

	/** Marks the code used if it is the user's and still unused; 1 means it was accepted. */
	@Modifying
	@Query("UPDATE BackupCode b SET b.usedAt = :now"
			+ " WHERE b.userId = :userId AND b.codeHash = :codeHash AND b.usedAt IS NULL")
	int markUsed(@Param("userId") long userId, @Param("codeHash") String codeHash, @Param("now") Instant now);

	@Modifying
	@Query("DELETE FROM BackupCode b WHERE b.userId = :userId")
	int deleteAllOfUser(@Param("userId") long userId);
}
