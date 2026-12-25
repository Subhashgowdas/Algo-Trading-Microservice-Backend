package com.algotrade.orderservice.charges;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ChargeAdjustmentRepository extends JpaRepository<ChargeAdjustment, Long> {

	/** The corrections of these fills, oldest first. */
	List<ChargeAdjustment> findByOrderIdInOrderById(Collection<Long> orderIds);

	List<ChargeAdjustment> findByPlanIdOrderById(long planId);

	/** Corrections made between {@code from} (included) and {@code to}: a day's, for its snapshot. */
	List<ChargeAdjustment> findByAtGreaterThanEqualAndAtLessThanOrderById(Instant from, Instant to);
}
