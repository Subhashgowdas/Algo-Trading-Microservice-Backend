package com.algotrade.orderservice.broker.model;

/** Every broker error maps to exactly one of these (see the design's adapter contract). */
public enum ErrorCategory {
	/** The broker login expired: refused, the user logs in again; nothing retried. */
	SESSION_EXPIRED,
	/** Refused by the broker: bad input, not enough margin or holdings. */
	REJECTED_BY_BROKER,
	/** Too many orders: refused before sending by the order rate gate, or HTTP 429 from the broker. */
	RATE_LIMITED,
	/** Repeated failures, circuit open: new orders refused, open ones untouched. */
	BROKER_DOWN
}
