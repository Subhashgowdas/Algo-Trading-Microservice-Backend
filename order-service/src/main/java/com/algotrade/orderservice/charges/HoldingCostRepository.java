package com.algotrade.orderservice.charges;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface HoldingCostRepository extends JpaRepository<HoldingCost, Long> {

	List<HoldingCost> findByPlanIdOrderById(long planId);

	/** Everyone's that became due in [from, to): a day's, for its snapshots. */
	List<HoldingCost> findByAtGreaterThanEqualAndAtLessThanOrderById(Instant from, Instant to);
}
