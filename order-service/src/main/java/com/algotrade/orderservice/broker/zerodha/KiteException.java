package com.algotrade.orderservice.broker.zerodha;

/** A Kite read (order book, lookup) that failed: the caller tries again later. */
public class KiteException extends RuntimeException {

	public KiteException(String message) {
		super(message);
	}
}
