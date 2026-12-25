package com.algotrade.orderservice.contracts;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface FreezeLimitRepository extends JpaRepository<FreezeLimit, Long> {

	List<FreezeLimit> findByBrokerCodeOrderByEffectiveFromDescIdDesc(String brokerCode);
}
