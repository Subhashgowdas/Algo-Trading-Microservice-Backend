package com.algotrade.authservice.exception;

/** The new password is too easy to guess (PasswordStrengthService). */
public class WeakPasswordException extends RuntimeException {

	public WeakPasswordException() {
		super("Password is too weak");
	}
}
