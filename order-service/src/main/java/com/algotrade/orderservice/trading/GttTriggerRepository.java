package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface GttTriggerRepository extends JpaRepository<GttTrigger, Long> {

	@Query("select g.userId from GttTrigger g where g.id = :id")
	Optional<Long> userIdOf(long id);

	List<GttTrigger> findByPlanIdOrderById(long planId);

	List<GttTrigger> findByPlanIdAndStateIn(long planId, Collection<GttTrigger.State> states);

	List<GttTrigger> findByUserIdAndStateIn(long userId, Collection<GttTrigger.State> states);

	List<GttTrigger> findByPlanIdInOrderById(Collection<Long> planIds);

	/** Live GTTs whose next check is due: an active one is read every few seconds, an unknown one looked for. */
	@Query("""
			select g.id from GttTrigger g
			where g.state in (com.algotrade.orderservice.trading.GttTrigger.State.PENDING_SEND,
			                  com.algotrade.orderservice.trading.GttTrigger.State.UNKNOWN,
			                  com.algotrade.orderservice.trading.GttTrigger.State.ACTIVE)
			  and g.nextCheckAt <= :now
			order by g.nextCheckAt""")
	List<Long> dueForCheck(Instant now, Limit limit);

	/** Every live GTT (on start-up). */
	@Query("""
			select g.id from GttTrigger g
			where g.state in (com.algotrade.orderservice.trading.GttTrigger.State.PENDING_SEND,
			                  com.algotrade.orderservice.trading.GttTrigger.State.UNKNOWN,
			                  com.algotrade.orderservice.trading.GttTrigger.State.ACTIVE)""")
	List<Long> live();

	/** A user's GTTs, newest first (the GTT list). */
	List<GttTrigger> findByUserIdOrderByIdDesc(long userId, Limit limit);
}
