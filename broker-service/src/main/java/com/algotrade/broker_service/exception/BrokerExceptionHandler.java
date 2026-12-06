package com.algotrade.broker_service.exception;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import jakarta.validation.ConstraintViolationException;

/**
 * Global REST exception handler for {@code broker-service}.
 *
 * Maps {@link BrokerException} and Bean Validation failures to clean, canonical
 * JSON error payloads using {@link BrokerException#getResolvedHttpStatus()}—never
 * leaking raw broker payloads, secrets, or servlet stack traces to callers.
 */
@RestControllerAdvice
public class BrokerExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(BrokerExceptionHandler.class);

	public record ApiErrorResponse(
			long timestamp,
			int status,
			String errorCode,
			String category,
			String brokerCode,
			String correlationId,
			String message,
			Map<String, String> fieldErrors
			) {}

	@ExceptionHandler(BrokerException.class)
	public ResponseEntity<ApiErrorResponse> handleBrokerException(BrokerException ex) {
		int httpStatus = ex.getResolvedHttpStatus();
		if (httpStatus >= 500) {
			log.error("BrokerException [{}]: {}", ex.getErrorCode(), ex.toString(), ex);
		} else {
			log.warn("BrokerException [{}]: broker={}, correlationId={}, msg={}",
					ex.getErrorCode(), ex.getBrokerCode(), ex.getCorrelationId(), ex.getMessage());
		}

		ApiErrorResponse body = new ApiErrorResponse(
				System.currentTimeMillis(),
				httpStatus,
				ex.getErrorCode().name(),
				ex.getErrorCode().getCategory().name(),
				ex.getBrokerCode(),
				ex.getCorrelationId(),
				ex.getMessage(),
				null
				);
		return ResponseEntity.status(httpStatus).body(body);
	}

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ApiErrorResponse> handleValidationException(MethodArgumentNotValidException ex) {
		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (FieldError err : ex.getBindingResult().getFieldErrors()) {
			fieldErrors.putIfAbsent(err.getField(), err.getDefaultMessage());
		}

		ApiErrorResponse body = new ApiErrorResponse(
				System.currentTimeMillis(),
				HttpStatus.BAD_REQUEST.value(),
				ErrorCode.VALIDATION_ERROR.name(),
				ErrorCode.VALIDATION_ERROR.getCategory().name(),
				null,
				null,
				"Request validation failed",
				fieldErrors
				);
		return ResponseEntity.badRequest().body(body);
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ApiErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {
		Map<String, String> violations = new LinkedHashMap<>();
		ex.getConstraintViolations().forEach(v ->
		violations.putIfAbsent(v.getPropertyPath().toString(), v.getMessage()));

		ApiErrorResponse body = new ApiErrorResponse(
				System.currentTimeMillis(),
				HttpStatus.BAD_REQUEST.value(),
				ErrorCode.VALIDATION_ERROR.name(),
				ErrorCode.VALIDATION_ERROR.getCategory().name(),
				null,
				null,
				"Request constraint violation",
				violations
				);
		return ResponseEntity.badRequest().body(body);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ApiErrorResponse> handleMalformedJson(HttpMessageNotReadableException ex) {
		ApiErrorResponse body = new ApiErrorResponse(
				System.currentTimeMillis(),
				HttpStatus.BAD_REQUEST.value(),
				ErrorCode.VALIDATION_ERROR.name(),
				ErrorCode.VALIDATION_ERROR.getCategory().name(),
				null,
				null,
				"Malformed JSON request payload",
				null
				);
		return ResponseEntity.badRequest().body(body);
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ApiErrorResponse> handleUnexpectedException(Exception ex) {
		// Spring MVC's own errors (unknown route, wrong method, unsupported media type, missing
		// parameter) carry their HTTP status; they are client errors, not server faults.
		if (ex instanceof ErrorResponse errorResponse && errorResponse.getStatusCode().is4xxClientError()) {
			HttpStatus status = HttpStatus.valueOf(errorResponse.getStatusCode().value());
			return ResponseEntity.status(status).body(new ApiErrorResponse(System.currentTimeMillis(), status.value(),
					status == HttpStatus.NOT_FOUND ? ErrorCode.NOT_FOUND.name() : ErrorCode.VALIDATION_ERROR.name(),
					ErrorCode.VALIDATION_ERROR.getCategory().name(), null, null, status.getReasonPhrase(), null));
		}
		log.error("Unhandled exception in broker-service", ex);
		ApiErrorResponse body = new ApiErrorResponse(
				System.currentTimeMillis(),
				HttpStatus.INTERNAL_SERVER_ERROR.value(),
				ErrorCode.INTERNAL_ERROR.name(),
				ErrorCode.INTERNAL_ERROR.getCategory().name(),
				null,
				null,
				"An unexpected internal error occurred",
				null
				);
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
	}
}