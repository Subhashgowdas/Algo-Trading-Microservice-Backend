package com.algotrade.orderservice.trading;

import org.springframework.http.HttpStatus;

import lombok.Getter;

/** A refused trading request, with the status and the stable code the client sees. */
@Getter
public class TradingException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final HttpStatus status;
	private final String code;

	private TradingException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static TradingException notFound(String code, String message) {
		return new TradingException(HttpStatus.NOT_FOUND, code, message);
	}

	public static TradingException invalid(String code, String message) {
		return new TradingException(HttpStatus.BAD_REQUEST, code, message);
	}

	public static TradingException conflict(String code, String message) {
		return new TradingException(HttpStatus.CONFLICT, code, message);
	}

	/** Fail closed: something an order needs cannot be read right now; nothing was placed. */
	public static TradingException unavailable(String code, String message) {
		return new TradingException(HttpStatus.SERVICE_UNAVAILABLE, code, message);
	}
}
