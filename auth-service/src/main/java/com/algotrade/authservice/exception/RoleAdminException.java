package com.algotrade.authservice.exception;

import org.springframework.http.HttpStatus;

import lombok.Getter;

/** A refused role or role-assignment change, with the status and stable code the client sees. */
@Getter
public class RoleAdminException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final HttpStatus status;
	private final String code;

	private RoleAdminException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	public static RoleAdminException notFound(String code, String message) {
		return new RoleAdminException(HttpStatus.NOT_FOUND, code, message);
	}

	public static RoleAdminException invalid(String code, String message) {
		return new RoleAdminException(HttpStatus.BAD_REQUEST, code, message);
	}

	public static RoleAdminException conflict(String code, String message) {
		return new RoleAdminException(HttpStatus.CONFLICT, code, message);
	}
}
