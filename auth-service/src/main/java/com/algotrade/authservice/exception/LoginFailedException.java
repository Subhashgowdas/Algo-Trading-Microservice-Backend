package com.algotrade.authservice.exception;

/**
 * Wrong email or password. {@code attemptsLeft}: wrong passwords left before this client is locked
 * out, sent from the third failure on (null before, or when unknown). It is counted the same way for
 * emails without an account, so it reveals nothing about which emails are registered.
 */
public class LoginFailedException extends RuntimeException {

	private final Integer attemptsLeft;

	public LoginFailedException(Integer attemptsLeft) {
		super("Invalid email or password");
		this.attemptsLeft = attemptsLeft;
	}

	public Integer getAttemptsLeft() {
		return attemptsLeft;
	}
}
