package com.algotrade.orderservice.contracts;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ContractMultiplierRepository extends JpaRepository<ContractMultiplier, Long> {

	List<ContractMultiplier> findByBrokerCodeOrderByEffectiveFromDescIdDesc(String brokerCode);
}
