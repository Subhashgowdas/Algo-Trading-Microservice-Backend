package com.algotrade.orderservice.trading;

import java.util.Collections;
import java.util.EnumMap;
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

	/** Where each state may go next; a state not listed is final. */
	private static final Map<OrderStatus, Set<OrderStatus>> MOVES = moves();

	private static Map<OrderStatus, Set<OrderStatus>> moves() {
		Map<OrderStatus, Set<OrderStatus>> moves = new EnumMap<>(OrderStatus.class);
		for (OrderStatus status : values()) {
			moves.put(status, EnumSet.noneOf(OrderStatus.class));
		}
		moves.put(PENDING_SEND, EnumSet.of(OPEN, UNKNOWN, FILLED, CANCELLED, REJECTED));
		moves.put(UNKNOWN, EnumSet.of(OPEN, FILLED, CANCELLED, REJECTED));
		moves.put(OPEN, EnumSet.of(FILLED, CANCELLED));
		moves.replaceAll((status, next) -> Collections.unmodifiableSet(next));
		return Collections.unmodifiableMap(moves);
	}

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
