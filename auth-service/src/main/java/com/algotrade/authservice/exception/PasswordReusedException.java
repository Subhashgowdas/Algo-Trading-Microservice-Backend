package com.algotrade.authservice.exception;

/** The new password is the current one or one of the last few. */
public class PasswordReusedException extends RuntimeException {

	public PasswordReusedException() {
		super("Choose a password you haven't used on AlgoTrade before.");
	}
}
