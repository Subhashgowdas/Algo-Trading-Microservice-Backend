package com.algotrade.orderservice.broker.model;

/** How long an order waits: DAY until the close, IOC fills at once or is cancelled, TTL for some minutes. */
public enum Validity {
	DAY, IOC, TTL
}
