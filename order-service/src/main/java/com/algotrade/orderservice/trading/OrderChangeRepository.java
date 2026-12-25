package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface OrderChangeRepository extends JpaRepository<OrderChange, Long> {

	/** The change's user, without loading the change (so it is read fresh after the user's lock). */
	@Query("select c.userId from OrderChange c where c.id = :id")
	java.util.Optional<Long> userIdOf(long id);

	List<OrderChange> findByUserIdAndClientKey(long userId, String clientKey);

	List<OrderChange> findByPlanIdAndStateIn(long planId, Collection<OrderChange.State> states);

	List<OrderChange> findByOrderIdAndStateIn(long orderId, Collection<OrderChange.State> states);

	/** Changes whose outcome is not known and whose next look is due. */
	@Query("""
			select c.id from OrderChange c
			where c.state in (com.algotrade.orderservice.trading.OrderChange.State.SENT,
			                  com.algotrade.orderservice.trading.OrderChange.State.ACCEPTED,
			                  com.algotrade.orderservice.trading.OrderChange.State.UNKNOWN)
			  and c.nextCheckAt <= :now
			order by c.nextCheckAt
			""")
	List<Long> dueForCheck(Instant now, Limit limit);

	/** Every change whose outcome is not known (on start-up). */
	@Query("""
			select c.id from OrderChange c
			where c.state in (com.algotrade.orderservice.trading.OrderChange.State.SENT,
			                  com.algotrade.orderservice.trading.OrderChange.State.ACCEPTED,
			                  com.algotrade.orderservice.trading.OrderChange.State.UNKNOWN)
			order by c.id
			""")
	List<Long> unsettled();
}
