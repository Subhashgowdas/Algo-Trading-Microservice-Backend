package com.algotrade.orderservice.charges;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ChargeRateRepository extends JpaRepository<ChargeRate, Long> {

	/** Every rate of the broker's segment in force by {@code at} (older ones too), newest first. */
	List<ChargeRate> findByBrokerCodeAndSegmentAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
			String brokerCode, Segment segment, Instant at);

	/** The broker's whole history, newest first. */
	List<ChargeRate> findByBrokerCodeOrderByEffectiveFromDescIdDesc(String brokerCode);
}
