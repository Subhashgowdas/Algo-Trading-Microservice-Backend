package com.algotrade.orderservice.broker;

import java.util.Optional;

import com.algotrade.orderservice.trading.OrderType;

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
	SendResult cancel(CancelRequest request);

	/**
	 * Changes an open order's price or trigger. Accepted means the broker took the request, not that
	 * the order changed: the change is confirmed from its order book ({@link BrokerOrderReport#limitPrice}).
	 */
	SendResult modify(ModifyRequest request);

	/**
	 * Why the broker would refuse such an order before it is sent (e.g. a product its exchange does
	 * not have), or empty. Checked when a plan is made, so a plan never waits on an order that
	 * cannot go. The capability list is checked separately.
	 */
	default Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
		return Optional.empty();
	}

	/** The product a plan uses when it names none. */
	default Product defaultProduct(String instrument) {
		return Product.CNC;
	}

	/** The order the broker holds under our tag, or empty if it has none (the send never arrived). */
	Optional<BrokerOrderReport> findByTag(long userId, String tag);

	/**
	 * The order under the broker's own id: an order a GTT placed carries no tag of ours. Empty when the
	 * broker has none (or cannot look orders up this way).
	 */
	default Optional<BrokerOrderReport> findByBrokerOrderId(long userId, String brokerOrderId) {
		return Optional.empty();
	}

	/**
	 * Re-books an open position in another product (no trade). Same rules as a send: never retried;
	 * an answer that cannot be trusted is Unknown, then {@link #positionQuantity} tells.
	 */
	default SendResult convert(ConvertRequest request) {
		return new SendResult.Rejected(ErrorCategory.REJECTED_BY_BROKER, code() + " cannot convert positions.");
	}

	/**
	 * The broker's net quantity of the instrument in {@code product} now (0: none); empty when this
	 * broker cannot say.
	 *
	 * @throws RuntimeException when the broker cannot be asked
	 */
	default Optional<Integer> positionQuantity(long userId, String instrument, Product product) {
		return Optional.empty();
	}
}
