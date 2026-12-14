package com.algotrade.broker_service.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.algotrade.broker_service.entity.BrokerAccount;

/** Every user-facing query is scoped by user id, so one user can never read another user's account. */
public interface BrokerAccountRepository extends JpaRepository<BrokerAccount, Long> {

	Optional<BrokerAccount> findByUserIdAndBrokerCode(Long userId, String brokerCode);

	List<BrokerAccount> findByUserIdOrderByBrokerCode(Long userId);

	/** Accounts whose session token has ended, for the morning sweep (a batch at a time). */
	@Query("select a from BrokerAccount a where a.accessTokenExpiresAt <= :now order by a.id")
	List<BrokerAccount> findExpiredSessions(@Param("now") Instant now, Limit limit);

	/**
	 * Drops one ended session token, keeping when it ended. Bumps the version like any change, so
	 * an older cached copy can no longer be written back. Does nothing if the row changed meanwhile
	 * (e.g. the user logged in again): returns 0 then.
	 */
	@Modifying
	@Query("""
			update BrokerAccount a
			   set a.lastSessionExpiresAt = a.accessTokenExpiresAt,
			       a.encryptedAccessToken = null,
			       a.accessTokenExpiresAt = null,
			       a.version = a.version + 1,
			       a.updatedAt = :now
			 where a.id = :id and a.version = :version and a.accessTokenExpiresAt <= :now""")
	int clearExpiredSession(@Param("id") long id, @Param("version") long version, @Param("now") Instant now);
}
