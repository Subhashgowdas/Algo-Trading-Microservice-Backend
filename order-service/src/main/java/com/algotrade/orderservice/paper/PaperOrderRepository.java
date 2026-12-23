package com.algotrade.orderservice.paper;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface PaperOrderRepository extends JpaRepository<PaperOrder, Long> {

	/** A trader with an open order on an instrument. */
	record Waiting(long userId, String instrument) {}

	Optional<PaperOrder> findByTagAndUserId(String tag, long userId);

	/** The order, locked: two price updates at once cannot fill it twice. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select o from PaperOrder o where o.id = :id")
	Optional<PaperOrder> lock(long id);

	/** The trader's open orders waiting on this instrument's price, oldest first. */
	@Query("select o.id from PaperOrder o where o.instrument = :instrument and o.userId = :userId and o.status = com.algotrade.orderservice.paper.PaperOrder.Status.OPEN order by o.id")
	List<Long> openOn(String instrument, long userId);

	/** Every trader and instrument with an open order, for the live price feed. */
	@Query("select distinct new com.algotrade.orderservice.paper.PaperOrderRepository$Waiting(o.userId, o.instrument) from PaperOrder o where o.status = com.algotrade.orderservice.paper.PaperOrder.Status.OPEN")
	List<Waiting> waiting();
}
