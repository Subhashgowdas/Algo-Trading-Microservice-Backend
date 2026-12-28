package com.algotrade.orderservice.broker.http;

/** The broker could not be asked, or gave no answer the order manager can decide on: ask again later. */
public class BrokerReadException extends RuntimeException {

	public BrokerReadException(String message) {
		super(message);
	}
}
