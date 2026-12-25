package com.algotrade.orderservice.settings;

import org.springframework.http.HttpStatus;

/** A refused settings request, with the status and the stable code the client sees. */
public class SettingsException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final SettingsError error;

	public SettingsException(SettingsError error, String message) {
		super(message);
		this.error = error;
	}

	public SettingsError getError() {
		return error;
	}

	public HttpStatus getStatus() {
		return error.status();
	}

	/** The code the client sees, e.g. PLAN_NOT_FOUND. */
	public String getCode() {
		return error.name();
	}
}
