package com.algotrade.orderservice.settings;

import org.springframework.http.HttpStatus;

import lombok.Getter;

/** A refused settings request, with the status and the stable code the client sees. */
@Getter
public class SettingsException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final HttpStatus status;
	private final String code;

	private SettingsException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static SettingsException notFound(String code, String message) {
		return new SettingsException(HttpStatus.NOT_FOUND, code, message);
	}

	public static SettingsException invalid(String code, String message) {
		return new SettingsException(HttpStatus.BAD_REQUEST, code, message);
	}

	public static SettingsException forbidden(String code, String message) {
		return new SettingsException(HttpStatus.FORBIDDEN, code, message);
	}

	public static SettingsException conflict(String code, String message) {
		return new SettingsException(HttpStatus.CONFLICT, code, message);
	}
}
