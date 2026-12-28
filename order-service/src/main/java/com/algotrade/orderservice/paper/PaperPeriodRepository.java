package com.algotrade.orderservice.paper;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface PaperPeriodRepository extends JpaRepository<PaperPeriod, Long> {

	Optional<PaperPeriod> findByUserIdAndEndedAtIsNull(long userId);

	/** Newest first. */
	List<PaperPeriod> findByUserIdOrderByNumberDesc(long userId);
}
