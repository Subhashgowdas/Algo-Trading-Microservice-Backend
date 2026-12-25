package com.algotrade.orderservice.broker.model;

/** Live data could not be read: why decides what the trader is told. */
public class BrokerDataException extends RuntimeException {

	public enum Reason {
		/** No broker session today, or the broker refused it: log in to the broker. */
		NOT_LOGGED_IN,
		/** The broker (or broker-service) did not answer, refused for load, or answered nonsense. */
		UNAVAILABLE
	}

	private final Reason reason;

	public BrokerDataException(Reason reason, String message) {
		super(message);
		this.reason = reason;
	}

	public Reason reason() {
		return reason;
	}
}
