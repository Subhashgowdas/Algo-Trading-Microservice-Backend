package com.algotrade.authservice.exception;

/** Password reset asked for an email with no active account. */
public class EmailNotRegisteredException extends RuntimeException {

	public EmailNotRegisteredException() {
		super("Email not registered");
	}
}
