package com.algotrade.executiongateway;

/** The call left the gateway and no answer came: the broker may have acted on it. */
class NoAnswerException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	NoAnswerException(String message) {
		super(message);
	}
}
