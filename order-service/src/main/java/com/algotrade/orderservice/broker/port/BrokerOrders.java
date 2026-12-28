package com.algotrade.orderservice.broker.port;

import java.util.Optional;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.SendResult;

/**
 * Orders at one broker, in AlgoTrade's terms. Rules every broker keeps (the broker contract tests
 * check them):
 * <ul>
 *   <li>Never retry a send. A timeout, a reset connection or a 5xx is {@link SendResult.Unknown},
 *       not an error: the order may have gone through, and the reconciler finds out by tag.</li>
 *   <li>Every broker error maps to exactly one {@link ErrorCategory}.</li>
 *   <li>Status changes (fills, cancels) go to {@link OrderUpdates} as they happen, in any order
 *       and possibly twice: the order manager copes with both.</li>
 * </ul>
 */
public interface BrokerOrders {

	SendResult place(OrderRequest request);

	/** Cancelling is a request too: Accepted means the broker took it, the CANCELLED update follows. */
	SendResult cancel(CancelRequest request);

	/**
	 * Changes an open order's price or trigger. Accepted means the broker took the request, not that
	 * the order changed: the change is confirmed from its order book ({@link BrokerOrderReport#limitPrice}).
	 */
	SendResult modify(ModifyRequest request);

	/** The order the broker holds under our tag, or empty if it has none (the send never arrived). */
	Optional<BrokerOrderReport> findByTag(long userId, String tag);

	/**
	 * The order under the broker's own id: an order a GTT placed carries no tag of ours. Empty when the
	 * broker has none (or cannot look orders up this way).
	 */
	default Optional<BrokerOrderReport> findByBrokerOrderId(long userId, String brokerOrderId) {
		return Optional.empty();
	}
}
