package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface AccountLockRepository extends JpaRepository<AccountLock, Long> {

	/** Creates the user's lock row on the bound side unless it exists (safe when two requests race). */
	@Modifying
	@Query(value = """
			INSERT INTO account_locks (user_id, created_at)
			VALUES (:userId, :now)
			ON CONFLICT (user_id) DO NOTHING
			""", nativeQuery = true)
	int createIfAbsent(long userId, Instant now);

	/** Everyone who has ever traded on the bound side. */
	@Query("select l.userId from AccountLock l order by l.userId")
	List<Long> userIds();

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select l from AccountLock l where l.userId = :userId")
	Optional<AccountLock> lock(long userId);
}
