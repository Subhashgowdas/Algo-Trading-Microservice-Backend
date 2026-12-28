package com.algotrade.orderservice.alerts;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PriceAlertRepository extends JpaRepository<PriceAlert, Long> {

	List<PriceAlert> findByUserIdOrderByIdDesc(long userId);

	Optional<PriceAlert> findByIdAndUserId(long id, long userId);

	Optional<PriceAlert> findFirstByUserIdAndBrokerCodeAndInstrumentAndPrice(long userId, String brokerCode,
			String instrument, BigDecimal price);

	long countByUserId(long userId);

	/** Everyone's that are on. */
	List<PriceAlert> findByActiveTrue();
}
