package com.algotrade.orderservice.charges;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface FillChargeRepository extends JpaRepository<FillCharge, Long> {

	Optional<FillCharge> findByOrderId(long orderId);

	List<FillCharge> findByPlanIdOrderById(long planId);

	/** One account's fills between two instants, in order. */
	List<FillCharge> findByUserIdAndBrokerCodeAndFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(long userId,
			String brokerCode, Instant from, Instant to);

	/** Fills between {@code from} (included) and {@code to}, oldest first: a day's, for its snapshot. */
	List<FillCharge> findByFilledAtGreaterThanEqualAndFilledAtLessThanOrderById(Instant from, Instant to);

	/** One account's fills of a scrip in this window (a day), in the order they were recorded: for netting. */
	@Query("select c from FillCharge c where c.userId = :userId and c.brokerCode = :brokerCode"
			+ " and c.instrument = :instrument and c.filledAt >= :from and c.filledAt < :to order by c.id")
	List<FillCharge> scripDay(long userId, String brokerCode, String instrument, Instant from, Instant to);
}
