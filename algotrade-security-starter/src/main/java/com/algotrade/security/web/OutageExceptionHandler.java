package com.algotrade.security.web;

import java.io.IOException;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.dao.UncategorizedDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The database or Redis cannot be reached: 503 TEMPORARILY_UNAVAILABLE with Retry-After, so a client
 * can tell an outage (try again) from a fault (500). The store may have gone away after part of the work
 * was saved, so the answer does not claim that nothing was done. Only in services that use one of them
 * (spring-tx on the class path).
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE - 10) // ahead of CommonExceptionHandler's catch-all
public class OutageExceptionHandler {

	public static final String CODE = "TEMPORARILY_UNAVAILABLE";
	static final Duration RETRY_AFTER = Duration.ofSeconds(5);

	private static final Logger log = LoggerFactory.getLogger(OutageExceptionHandler.class);

	/** A connection that broke in the middle of a call (Redis reports it so); anything else here is a fault. */
	@ExceptionHandler(UncategorizedDataAccessException.class)
	public ResponseEntity<ProblemDetail> uncategorized(UncategorizedDataAccessException ex) {
		return ex.contains(IOException.class) ? storeUnreachable(ex) : CommonExceptionHandler.unexpected(ex);
	}

	@ExceptionHandler({ CannotCreateTransactionException.class, DataAccessResourceFailureException.class,
			TransientDataAccessResourceException.class, QueryTimeoutException.class })
	public ResponseEntity<ProblemDetail> storeUnreachable(RuntimeException ex) {
		Throwable cause = ex;
		while (cause.getCause() != null && cause.getCause() != cause) {
			cause = cause.getCause();
		}
		log.error("Request refused, a store cannot be reached: {} ({}: {})", ex.getClass().getSimpleName(),
				cause.getClass().getSimpleName(), cause.getMessage());
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
				.header(HttpHeaders.RETRY_AFTER, Long.toString(RETRY_AFTER.toSeconds()))
				.body(ProblemDetails.of(HttpStatus.SERVICE_UNAVAILABLE, CODE,
						"Temporarily unavailable, so this may not have been done. Try again in a few seconds."));
	}
}
