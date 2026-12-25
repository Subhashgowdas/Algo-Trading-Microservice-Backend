package com.algotrade.authservice.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.authservice.entity.PasswordHistoryEntry;

public interface PasswordHistoryRepository extends JpaRepository<PasswordHistoryEntry, Long> {

	List<PasswordHistoryEntry> findTop5ByUserIdOrderByCreatedAtDescIdDesc(long userId);

	/** Keeps only the newest {@code keep} entries of the user. */
	@Modifying
	@Query(value = "DELETE FROM password_history WHERE fk_user_id = :userId AND id NOT IN ("
			+ "SELECT id FROM password_history WHERE fk_user_id = :userId ORDER BY created_at DESC, id DESC LIMIT :keep)",
			nativeQuery = true)
	int keepNewest(@Param("userId") long userId, @Param("keep") int keep);
}
