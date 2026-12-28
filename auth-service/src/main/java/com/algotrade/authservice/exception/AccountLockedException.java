package com.algotrade.authservice.exception;

import java.time.Duration;

/** Too many wrong passwords for the account: sign-in is locked until {@code retryAfter} has passed (423). */
public class AccountLockedException extends TooManyRequestsException {

	public AccountLockedException(Duration retryAfter) {
		super("Too many failed attempts. Try again later.", retryAfter);
	}
}
