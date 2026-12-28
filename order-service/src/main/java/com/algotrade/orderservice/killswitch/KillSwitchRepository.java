package com.algotrade.orderservice.killswitch;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface KillSwitchRepository extends JpaRepository<KillSwitch, KillSwitch.Key> {

	/** Creates the switch (off) unless it exists, safe when two requests race. */
	@Modifying
	@Query(value = """
			INSERT INTO kill_switches (user_id, scope, engaged, changed_by, updated_at)
			VALUES (:userId, :scope, FALSE, :by, :now)
			ON CONFLICT (user_id, scope) DO NOTHING
			""", nativeQuery = true)
	int createIfAbsent(long userId, String scope, long by, Instant now);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select k from KillSwitch k where k.userId = :userId and k.scope = :scope")
	Optional<KillSwitch> lock(long userId, String scope);

	/** Every switch of these users, all scopes. */
	List<KillSwitch> findByUserIdIn(List<Long> userIds);
}
