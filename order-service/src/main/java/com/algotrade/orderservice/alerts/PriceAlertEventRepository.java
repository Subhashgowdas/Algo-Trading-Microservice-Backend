package com.algotrade.orderservice.alerts;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface PriceAlertEventRepository extends JpaRepository<PriceAlertEvent, Long> {

	List<PriceAlertEvent> findByIdGreaterThanAndIdLessThanEqualOrderById(long after, long until, Limit limit);

	/** The last one of {@code before} or earlier; 0: none. */
	@Query("select coalesce(max(e.id), 0) from PriceAlertEvent e where e.at <= :before")
	long lastId(Instant before);
}
