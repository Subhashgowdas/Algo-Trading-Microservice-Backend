package com.algotrade.orderservice.trading;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface OrderEventRepository extends JpaRepository<OrderEvent, Long> {

	List<OrderEvent> findByPlanIdAndUserIdOrderById(long planId, long userId);

	/** One order's journal (the order book's detail). */
	List<OrderEvent> findByOrderIdAndUserIdOrderById(long orderId, long userId);
}
