package com.algotrade.orderservice.charges;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ExpirySettlementRepository extends JpaRepository<ExpirySettlement, Long> {

	Optional<ExpirySettlement> findByPlanId(long planId);

	List<ExpirySettlement> findByUserIdAndOutcomeOrderByIdDesc(long userId, ExpirySettlement.Outcome outcome);

	/** Settlements between {@code from} (included) and {@code to}: a day's, for its snapshot. */
	List<ExpirySettlement> findBySettledAtGreaterThanEqualAndSettledAtLessThanOrderById(Instant from, Instant to);
}
