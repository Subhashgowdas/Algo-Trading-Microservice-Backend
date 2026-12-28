package com.algotrade.orderservice.trading;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface BrokerOrderRepository extends JpaRepository<BrokerOrder, Long> {

	Optional<BrokerOrder> findByTag(String tag);

	/** The order's user, without loading the order (so it is read fresh after the user's lock). */
	@Query("select o.userId from BrokerOrder o where o.id = :id")
	Optional<Long> userIdOf(long id);

	List<BrokerOrder> findByPlanIdOrderById(long planId);

	/** The order book: a user's orders made since {@code since}, and older ones still live; newest first. */
	@Query("""
			select o from BrokerOrder o
			where o.userId = :userId and (o.createdAt >= :since or o.status in :live)
			order by o.id desc
			""")
	List<BrokerOrder> book(long userId, Instant since, Collection<OrderStatus> live, Limit limit);

	Optional<BrokerOrder> findByIdAndUserId(long id, long userId);

	/** An order known by the broker's id (one a GTT placed carries no tag of ours). */
	Optional<BrokerOrder> findFirstByBrokerCodeAndBrokerOrderId(String brokerCode, String brokerOrderId);

	/**
	 * Orders that should have closed their position but have not filled since {@code before}: stops at their
	 * limit (placed by a GTT, or their trigger reached) and exits.
	 */
	@Query("""
			select o.id from BrokerOrder o
			where o.status = com.algotrade.orderservice.trading.OrderStatus.OPEN
			  and o.cancelRequestedAt is null
			  and ((o.role = com.algotrade.orderservice.trading.OrderRole.STOP
			          and ((o.gttId is not null and o.sentAt <= :before) or o.triggeredAt <= :before))
			       or (o.role = com.algotrade.orderservice.trading.OrderRole.EXIT and o.sentAt <= :before))
			order by o.id
			""")
	List<Long> closingUnfilled(Instant before, Limit limit);

	List<BrokerOrder> findByPlanIdInOrderById(Collection<Long> planIds);

	List<BrokerOrder> findByPlanIdAndStatusIn(long planId, Collection<OrderStatus> statuses);

	/** A broker's orders in these states, for every user (the Kite order stream watches the live ones). */
	List<BrokerOrder> findByBrokerCodeAndStatusIn(String brokerCode, Collection<OrderStatus> statuses);

	/** Orders whose outcome is not known and whose next lookup is due. */
	@Query("""
			select o.id from BrokerOrder o
			where o.status in (com.algotrade.orderservice.trading.OrderStatus.PENDING_SEND,
			                   com.algotrade.orderservice.trading.OrderStatus.UNKNOWN)
			  and o.nextLookupAt <= :now
			order by o.nextLookupAt
			""")
	List<Long> dueForLookup(Instant now, Limit limit);

	/** Every order whose outcome is not known (on start-up, before anything else runs). */
	@Query("""
			select o.id from BrokerOrder o
			where o.status in (com.algotrade.orderservice.trading.OrderStatus.PENDING_SEND,
			                   com.algotrade.orderservice.trading.OrderStatus.UNKNOWN)
			order by o.id
			""")
	List<Long> unsettled();

	/** Open orders whose cancel was asked for before {@code before} and has not been confirmed. */
	@Query("""
			select o.id from BrokerOrder o
			where o.status = com.algotrade.orderservice.trading.OrderStatus.OPEN
			  and o.cancelRequestedAt <= :before
			order by o.id
			""")
	List<Long> cancelsUnconfirmed(Instant before, Limit limit);
}
