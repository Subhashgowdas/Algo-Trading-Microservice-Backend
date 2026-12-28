package com.algotrade.executiongateway;

import org.springframework.http.HttpStatus;

/** Nothing reached the broker, and why: the caller may refuse the order, or ask the other gateway (503). */
class NotSentException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	enum Why {
		/** Not a call this gateway makes. */
		NOT_ALLOWED(HttpStatus.FORBIDDEN, "CALL_NOT_ALLOWED"),
		NOT_LOGGED_IN(HttpStatus.CONFLICT, "BROKER_LOGIN_NEEDED"),
		RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED"),
		/** This gateway cannot reach the broker, or the session; another one may. */
		UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "BROKER_UNAVAILABLE");

		private final HttpStatus status;
		private final String code;

		Why(HttpStatus status, String code) {
			this.status = status;
			this.code = code;
		}

		HttpStatus status() {
			return status;
		}

		String code() {
			return code;
		}
	}

	private final Why why;

	NotSentException(Why why, String message) {
		super(message);
		this.why = why;
	}

	Why why() {
		return why;
	}
}
