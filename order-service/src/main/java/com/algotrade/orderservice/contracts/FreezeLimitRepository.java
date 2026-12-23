package com.algotrade.orderservice.contracts;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface FreezeLimitRepository extends JpaRepository<FreezeLimit, Long> {

	/** The rows of these underlyings (the underlying and {@code *}) started by {@code at}, newest first. */
	List<FreezeLimit> findByBrokerCodeAndExchangeAndUnderlyingInAndEffectiveFromLessThanEqualOrderByEffectiveFromDescIdDesc(
			String brokerCode, String exchange, Collection<String> underlyings, Instant at);

	List<FreezeLimit> findByBrokerCodeOrderByEffectiveFromDescIdDesc(String brokerCode);
}
