package com.algotrade.orderservice.broker;

import java.util.Optional;

/**
 * One broker, in AlgoTrade's own terms. The order manager talks only to this interface; nothing
 * broker-specific leaks above it, so adding a broker means writing one adapter.
 * <p>
 * Rules every adapter keeps:
 * <ul>
 *   <li>Never retry a send. A timeout, a reset connection or a 5xx is {@link SendResult.Unknown},
 *       not an error: the order may have gone through, and the reconciler finds out by tag.</li>
 *   <li>Every broker error maps to exactly one {@link ErrorCategory}.</li>
 *   <li>Status changes (fills, cancels) go to the {@link OrderUpdateListener} as they happen, in
 *       any order and possibly twice: the order manager copes with both.</li>
 * </ul>
 */
public interface BrokerAdapter {

	/** The broker code plans carry, e.g. PAPER or ZERODHA. */
	String code();

	BrokerCapabilities capabilities();

	SendResult place(OrderRequest request);

	/** Cancelling is a request too: Accepted means the broker took it, the CANCELLED update follows. */
	SendResult cancel(long userId, String brokerOrderId);

	/** The order the broker holds under our tag, or empty if it has none (the send never arrived). */
	Optional<BrokerOrderReport> findByTag(long userId, String tag);
}
