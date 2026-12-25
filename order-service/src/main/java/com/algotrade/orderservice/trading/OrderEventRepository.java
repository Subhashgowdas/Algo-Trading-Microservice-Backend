package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface OrderEventRepository extends JpaRepository<OrderEvent, Long> {

	List<OrderEvent> findByPlanIdAndUserIdOrderById(long planId, long userId);

	/** The newest line written up to {@code until}; 0 when there is none. */
	@Query("select coalesce(max(e.id), 0) from OrderEvent e where e.at <= :until")
	long lastId(Instant until);

	List<OrderEvent> findByIdGreaterThanAndIdLessThanEqualAndTypeInOrderById(long after, long end,
			Collection<String> types, Limit limit);

	/** One order's journal (the order book's detail). */
	List<OrderEvent> findByOrderIdAndUserIdOrderById(long orderId, long userId);
}
