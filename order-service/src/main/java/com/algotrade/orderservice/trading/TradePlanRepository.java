package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TradePlanRepository extends JpaRepository<TradePlan, Long> {

	/** Everything the discipline engine reads: active plans, and plans created or closed since {@code since}. */
	@Query("""
			select p from TradePlan p
			where p.userId = :userId
			  and (p.status in :active or p.createdAt >= :since or p.closedAt >= :since)
			""")
	List<TradePlan> recentAndActive(long userId, Instant since, Collection<PlanStatus> active);

	@EntityGraph(attributePaths = "checks")
	Optional<TradePlan> findByIdAndUserId(long id, long userId);

	/** Plans whose conversion was sent with no answer and is due to be checked. */
	@Query("""
			select p.id from TradePlan p
			where p.convertSentAt is not null and p.convertNextCheckAt <= :now
			order by p.convertNextCheckAt
			""")
	List<Long> convertsDue(Instant now, Limit limit);

	/** Plans with a conversion on its way, sent or not (on start-up). */
	@Query("select p.id from TradePlan p where p.convertRequestedAt is not null order by p.id")
	List<Long> converting();

	/** Checks load lazily, in batches (hibernate.default_batch_fetch_size), not joined: a join would page in memory. */
	List<TradePlan> findByUserIdOrderByIdDesc(long userId, Limit limit);

	List<TradePlan> findByUserIdAndStatusInOrderByIdDesc(long userId, Collection<PlanStatus> statuses);

	Optional<TradePlan> findByUserIdAndClientKey(long userId, String clientKey);

	List<TradePlan> findByUserIdAndStatus(long userId, PlanStatus status);

	/** The user's plans closed in [from, to): a paper period's trades. */
	List<TradePlan> findByUserIdAndStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(long userId,
			PlanStatus status, java.time.Instant from, java.time.Instant to);

	/** Everyone's plans closed in [from, to): a day's, for its snapshots. */
	List<TradePlan> findByStatusAndClosedAtGreaterThanEqualAndClosedAtLessThanOrderById(PlanStatus status,
			java.time.Instant from, java.time.Instant to);

	List<TradePlan> findByStatus(PlanStatus status);

	/** Intraday plans still waiting or open: AlgoTrade closes them before the broker's square-off. */
	List<TradePlan> findByProductAndStatusIn(com.algotrade.orderservice.broker.Product product, Collection<PlanStatus> statuses);
}
