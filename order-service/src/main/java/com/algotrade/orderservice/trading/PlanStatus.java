package com.algotrade.orderservice.trading;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * REJECTED by the discipline engine; PENDING_ENTRY until the entry fills; OPEN; then CLOSED.
 * A waiting plan can be CANCELLED, or FAILED when its entry never reached the market.
 */
public enum PlanStatus {
	REJECTED, PENDING_ENTRY, OPEN, CLOSED, CANCELLED, FAILED;

	/** Where each state may go next; a state not listed is final. */
	private static final Map<PlanStatus, Set<PlanStatus>> MOVES = moves();

	/** The plans still at work: waiting for their entry, or open. */
	public static final Set<PlanStatus> ACTIVE = Collections.unmodifiableSet(EnumSet.of(PENDING_ENTRY, OPEN));

	public boolean isActive() {
		return this == PENDING_ENTRY || this == OPEN;
	}

	public boolean canMoveTo(PlanStatus next) {
		return MOVES.get(this).contains(next);
	}

	private static Map<PlanStatus, Set<PlanStatus>> moves() {
		Map<PlanStatus, Set<PlanStatus>> moves = new EnumMap<>(PlanStatus.class);
		for (PlanStatus status : values()) {
			moves.put(status, EnumSet.noneOf(PlanStatus.class));
		}
		moves.put(PENDING_ENTRY, EnumSet.of(OPEN, CANCELLED, FAILED));
		moves.put(OPEN, EnumSet.of(CLOSED));
		moves.replaceAll((status, next) -> Collections.unmodifiableSet(next));
		return Collections.unmodifiableMap(moves);
	}
}
