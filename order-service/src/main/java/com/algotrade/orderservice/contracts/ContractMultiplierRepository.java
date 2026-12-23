package com.algotrade.orderservice.contracts;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ContractMultiplierRepository extends JpaRepository<ContractMultiplier, Long> {

	/** The underlying's rows started by {@code at}, newest first (the first is in force). */
	List<ContractMultiplier> findByBrokerCodeAndExchangeAndUnderlyingAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
			String brokerCode, String exchange, String underlying, Instant at);

	List<ContractMultiplier> findByBrokerCodeOrderByEffectiveFromDescIdDesc(String brokerCode);
}
