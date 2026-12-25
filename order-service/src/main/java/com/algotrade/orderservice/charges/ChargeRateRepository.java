package com.algotrade.orderservice.charges;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ChargeRateRepository extends JpaRepository<ChargeRate, Long> {

	/** The broker's whole history, newest first. */
	List<ChargeRate> findByBrokerCodeOrderByEffectiveFromDescIdDesc(String brokerCode);
}
