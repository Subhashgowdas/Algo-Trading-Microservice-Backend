package com.algotrade.orderservice.zerodha;

/** A Kite read (order book, lookup) that failed: the caller tries again later. */
public class KiteException extends RuntimeException {

	public KiteException(String message) {
		super(message);
	}
}
