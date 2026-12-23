package com.algotrade.authservice.exception;

/**
 * The two-factor change does not fit the account's state (409): already set up, not set up, or
 * required by the platform so it cannot be turned off.
 */
public class TwoFactorStateException extends RuntimeException {

	private final String code;

	public TwoFactorStateException(String code, String message) {
		super(message);
		this.code = code;
	}

	public String getCode() {
		return code;
	}
}
