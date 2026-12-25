package com.algotrade.orderservice.trading;

import org.springframework.http.HttpStatus;

/** A refused trading request, with the status and the stable code the client sees. */
public class TradingException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final TradingError error;

	public TradingException(TradingError error, String message) {
		super(message);
		this.error = error;
	}

	public TradingError getError() {
		return error;
	}

	public HttpStatus getStatus() {
		return error.status();
	}

	/** The code the client sees, e.g. PLAN_NOT_FOUND. */
	public String getCode() {
		return error.name();
	}
}
