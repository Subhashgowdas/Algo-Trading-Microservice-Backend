package com.algotrade.authservice.exception;

/** The sign-up being confirmed is no longer pending (expired, or never started): start again. */
public class RegistrationExpiredException extends RuntimeException {

	public RegistrationExpiredException() {
		super("This sign-up has expired. Start again.");
	}
}
