package com.algotrade.orderservice.settings;

import org.springframework.http.HttpStatus;

/**
 * Every error code the settings API can answer, each with its HTTP status. The code is sent as it is spelled here
 * ({@link #name()}), so renaming one is a change to the API.
 */
public enum SettingsError {

	INVALID_BROKER(HttpStatus.BAD_REQUEST),
	INVALID_VALUE(HttpStatus.BAD_REQUEST),
	LOCKED_BY_ADMIN(HttpStatus.FORBIDDEN),
	ONE_TARGET(HttpStatus.BAD_REQUEST),
	OUTSIDE_GUARD_RAIL(HttpStatus.BAD_REQUEST),
	PRECOMMIT_ADMIN_ONLY(HttpStatus.BAD_REQUEST),
	ROLE_INVALID(HttpStatus.BAD_REQUEST),
	SCOPE_NOT_ALLOWED(HttpStatus.BAD_REQUEST),
	SETTING_LOCKED(HttpStatus.FORBIDDEN),
	SETTING_NOT_FOUND(HttpStatus.NOT_FOUND),
	TOO_MANY_BROKERS(HttpStatus.BAD_REQUEST);

	private final HttpStatus status;

	SettingsError(HttpStatus status) {
		this.status = status;
	}

	public HttpStatus status() {
		return status;
	}
}
