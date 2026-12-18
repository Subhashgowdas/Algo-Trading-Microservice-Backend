package com.algotrade.orderservice.trading;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * AlgoTrade's own order states; every broker's statuses are mapped onto them.
 * <pre>
 * PENDING_SEND ─┬─► OPEN ─┬─► FILLED
 *               │         └─► CANCELLED
 *               ├─► UNKNOWN ─► OPEN, FILLED, CANCELLED or REJECTED (found by tag)
 *               ├─► FILLED / CANCELLED (the broker's update can arrive before its answer)
 *               └─► REJECTED
 * </pre>
 * A move not drawn here is refused: a late broker update is journalled but never moves a final
 * order back.
 */
public enum OrderStatus {
	PENDING_SEND, OPEN, UNKNOWN, FILLED, CANCELLED, REJECTED;

	private static final Map<OrderStatus, Set<OrderStatus>> MOVES = Map.of(
			PENDING_SEND, EnumSet.of(OPEN, UNKNOWN, FILLED, CANCELLED, REJECTED),
			UNKNOWN, EnumSet.of(OPEN, FILLED, CANCELLED, REJECTED),
			OPEN, EnumSet.of(FILLED, CANCELLED),
			FILLED, EnumSet.noneOf(OrderStatus.class),
			CANCELLED, EnumSet.noneOf(OrderStatus.class),
			REJECTED, EnumSet.noneOf(OrderStatus.class));

	public boolean canMoveTo(OrderStatus next) {
		return MOVES.get(this).contains(next);
	}

	public boolean isFinal() {
		return MOVES.get(this).isEmpty();
	}

	/** At the broker, or possibly there: it may still fill. */
	public boolean isLive() {
		return this == PENDING_SEND || this == OPEN || this == UNKNOWN;
	}
}
