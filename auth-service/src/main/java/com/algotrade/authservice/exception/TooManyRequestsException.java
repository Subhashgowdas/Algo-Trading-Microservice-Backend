package com.algotrade.authservice.exception;

import java.time.Duration;

/** A rate limit was hit; carries how long the client should wait (sent as Retry-After). */
public class TooManyRequestsException extends RuntimeException {

	private final Duration retryAfter;

	public TooManyRequestsException(String message, Duration retryAfter) {
		super(message);
		this.retryAfter = retryAfter == null ? Duration.ZERO : retryAfter;
	}

	public Duration getRetryAfter() {
		return retryAfter;
	}
}
