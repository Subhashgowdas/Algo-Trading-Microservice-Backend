package com.algotrade.orderservice.killswitch;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface KillSwitchRepository extends JpaRepository<KillSwitch, Long> {

	/** Creates the switch (off) unless it exists, safe when two requests race. */
	@Modifying
	@Query(value = """
			INSERT INTO kill_switches (user_id, engaged, changed_by, updated_at)
			VALUES (:userId, FALSE, :by, :now)
			ON CONFLICT (user_id) DO NOTHING
			""", nativeQuery = true)
	int createIfAbsent(long userId, long by, Instant now);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select k from KillSwitch k where k.userId = :userId")
	Optional<KillSwitch> lock(long userId);

	List<KillSwitch> findByUserIdIn(List<Long> userIds);
}
