package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.algotrade.orderservice.broker.model.Product;

public interface TradePlanRepository extends JpaRepository<TradePlan, Long> {

	/**
	 * Everything the discipline engine reads: active plans, and plans created or closed since {@code since}.
	 * Refused plans count for nothing there, and are left out: a runaway strategy can make thousands, and
	 * every decision waits for this read.
	 */
	@Query("""
			select p from TradePlan p
			where p.userId = :userId
			  and p.status <> com.algotrade.orderservice.trading.PlanStatus.REJECTED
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

	/** Open positions whose exit was asked for (on start-up). */
	@Query("""
			select p.id from TradePlan p
			where p.status = com.algotrade.orderservice.trading.PlanStatus.OPEN and p.exitRequestedAt is not null
			order by p.id
			""")
	List<Long> closing();

	/** Open positions whose stop should be at the broker by now and is not known to be. */
	@Query("""
			select p.id from TradePlan p
			where p.stopDueAt <= :now and p.status = com.algotrade.orderservice.trading.PlanStatus.OPEN
			  and p.exitRequestedAt is null
			order by p.stopDueAt
			""")
	List<Long> stopsOverdue(Instant now, Limit limit);

	/** Positions in {@code product} open now, or closed since {@code since}: what may still owe for being held. */
	@Query("""
			select p.id from TradePlan p
			where p.product = :product and p.entryFilledAt is not null
			  and (p.status = com.algotrade.orderservice.trading.PlanStatus.OPEN or p.closedAt >= :since)
			order by p.id
			""")
	List<Long> held(com.algotrade.orderservice.broker.model.Product product, Instant since);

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

	/** The user's last plan closed before {@code before}: the last day they traded. */
	Optional<TradePlan> findFirstByUserIdAndStatusAndClosedAtLessThanOrderByClosedAtDesc(long userId, PlanStatus status,
			Instant before);

	/** How many plans the user made in [from, to) that ended up in this state (the refused ones, for the audit). */
	int countByUserIdAndStatusAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(long userId, PlanStatus status,
			Instant from, Instant to);

	List<TradePlan> findByStatus(PlanStatus status);

	/** The legs of a strategy, in the order they were given. */
	List<TradePlan> findByStrategyIdOrderById(long strategyId);

	List<TradePlan> findByStrategyIdInOrderById(Collection<Long> strategyIds);

	/**
	 * Plans in these states whose contract expires on or before {@code day}, oldest first: the ones an expiry
	 * may settle or cancel (shares have no expiry, so never come).
	 */
	List<TradePlan> findByExpiryLessThanEqualAndStatusInOrderById(LocalDate day, Collection<PlanStatus> statuses);

	/** Intraday plans still waiting or open: AlgoTrade closes them before the broker's square-off. */
	List<TradePlan> findByProductAndStatusIn(com.algotrade.orderservice.broker.model.Product product, Collection<PlanStatus> statuses);
}
