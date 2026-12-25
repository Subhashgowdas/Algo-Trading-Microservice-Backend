package com.algotrade.security.brokersession;

/** A broker session could not be read: broker-service did not answer, or refused. */
public class BrokerSessionException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public BrokerSessionException(String message) {
		super(message);
	}
}
