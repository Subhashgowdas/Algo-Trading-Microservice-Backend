package com.algotrade.orderservice.trading;

/**
 * PLACING until every leg has filled; OPEN; CLOSING while its legs are closed; then CLOSED, or FAILED when it was
 * never whole (what had filled was closed again).
 */
public enum StrategyStatus {
	PLACING, OPEN, CLOSING, CLOSED, FAILED;

	/** Orders or positions of it may still be at the broker. */
	public boolean isActive() {
		return this == PLACING || this == OPEN || this == CLOSING;
	}
}
