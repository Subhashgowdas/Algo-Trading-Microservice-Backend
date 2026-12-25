package com.algotrade.authservice.exception;

/** The password-reset token is unknown, used or expired: start the reset again. */
public class ResetTokenExpiredException extends RuntimeException {

	public ResetTokenExpiredException() {
		super("This password reset has expired. Start again.");
	}
}
