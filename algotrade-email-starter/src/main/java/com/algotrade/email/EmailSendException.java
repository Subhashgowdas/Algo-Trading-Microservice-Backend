package com.algotrade.email;

/**
 * An email was not sent. Services answer it with 503 (try again later): nothing about the request
 * was wrong. {@link EmailRecipientRejectedException} is the one case that is the caller's.
 */
public class EmailSendException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public EmailSendException(String message) {
		super(message);
	}

	public EmailSendException(String message, Throwable cause) {
		super(message, cause);
	}
}
