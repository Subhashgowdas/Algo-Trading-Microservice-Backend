package com.algotrade.orderservice.trading;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * REJECTED by the discipline engine; PENDING_ENTRY until the entry fills; OPEN; then CLOSED.
 * A waiting plan can be CANCELLED, or FAILED when its entry never reached the market.
 */
public enum PlanStatus {
	REJECTED, PENDING_ENTRY, OPEN, CLOSED, CANCELLED, FAILED;

	private static final Map<PlanStatus, Set<PlanStatus>> MOVES = Map.of(
			PENDING_ENTRY, EnumSet.of(OPEN, CANCELLED, FAILED),
			OPEN, EnumSet.of(CLOSED),
			REJECTED, EnumSet.noneOf(PlanStatus.class),
			CLOSED, EnumSet.noneOf(PlanStatus.class),
			CANCELLED, EnumSet.noneOf(PlanStatus.class),
			FAILED, EnumSet.noneOf(PlanStatus.class));

	public boolean isActive() {
		return this == PENDING_ENTRY || this == OPEN;
	}

	public boolean canMoveTo(PlanStatus next) {
		return MOVES.get(this).contains(next);
	}
}
