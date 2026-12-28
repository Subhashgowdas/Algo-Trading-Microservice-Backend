package com.algotrade.orderservice.settings;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.algotrade.security.web.ProblemDetails;

/**
 * {@link SettingsException} as problem+json with its {@code code}. Validation, malformed JSON and
 * unexpected errors are handled by the security starter's handler, which runs after this one.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SettingsExceptionHandler {

	@ExceptionHandler(SettingsException.class)
	public ResponseEntity<ProblemDetail> handle(SettingsException ex) {
		return ProblemDetails.response(ex.getStatus(), ex.getCode(), ex.getMessage());
	}
}
