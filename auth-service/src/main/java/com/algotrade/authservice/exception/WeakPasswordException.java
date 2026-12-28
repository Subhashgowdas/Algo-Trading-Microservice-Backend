package com.algotrade.authservice.exception;

/** The new password breaks a password rule (PasswordPolicy); the message names the first one. */
public class WeakPasswordException extends RuntimeException {

	public WeakPasswordException() {
		super("Password is too weak");
	}

	public WeakPasswordException(String message) {
		super(message);
	}
}
