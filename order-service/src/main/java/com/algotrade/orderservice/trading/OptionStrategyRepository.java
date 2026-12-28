package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface OptionStrategyRepository extends JpaRepository<OptionStrategy, Long> {

	Optional<OptionStrategy> findByIdAndUserId(long id, long userId);

	Optional<OptionStrategy> findByUserIdAndClientKey(long userId, String clientKey);

	List<OptionStrategy> findByUserIdOrderByIdDesc(long userId, Limit limit);

	List<OptionStrategy> findByUserIdAndStatusInOrderByIdDesc(long userId, Collection<StrategyStatus> statuses);

	/** Everyone's strategies in this state. */
	List<OptionStrategy> findByStatusOrderById(StrategyStatus status);

	/** Strategies not whole in time, or with a leg whose exit has to be tried again. */
	@Query("select s.id from OptionStrategy s where s.dueAt <= :now order by s.dueAt")
	List<Long> due(Instant now, Limit limit);

	@Query("select s.userId from OptionStrategy s where s.id = :id")
	Optional<Long> userIdOf(long id);
}
