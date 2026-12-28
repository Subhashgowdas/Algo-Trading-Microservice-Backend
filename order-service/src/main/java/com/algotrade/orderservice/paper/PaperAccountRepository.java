package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface PaperAccountRepository extends JpaRepository<PaperAccount, Long> {

	/** Creates the account with {@code capital} unless it exists (safe when two requests race). */
	@Modifying
	@Query(value = """
			INSERT INTO paper_accounts (user_id, starting_capital, cash, created_at, updated_at)
			VALUES (:userId, :capital, :capital, :now, :now)
			ON CONFLICT (user_id) DO NOTHING
			""", nativeQuery = true)
	int createIfAbsent(long userId, BigDecimal capital, Instant now);

	/** The account, locked until the transaction ends: the user's changes happen one at a time. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select a from PaperAccount a where a.userId = :userId")
	Optional<PaperAccount> lock(long userId);
}
