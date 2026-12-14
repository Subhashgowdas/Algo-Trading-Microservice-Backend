package com.algotrade.authservice.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.algotrade.email.EmailRecipientRejectedException;
import com.algotrade.email.EmailSendException;
import com.algotrade.security.web.ProblemDetails;

/**
 * auth-service's own errors as problem+json, with a stable {@code code} per case. Spring MVC errors
 * (validation, malformed JSON, unknown route) and anything unexpected are handled by the security
 * starter's CommonExceptionHandler, which runs after this one; so no catch-all here.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class GlobalExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

	@ExceptionHandler(BadCredentialsException.class)
	public ResponseEntity<ProblemDetail> badCredentials(BadCredentialsException ex) {
		return ProblemDetails.response(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password");
	}

	@ExceptionHandler(InvalidRefreshTokenException.class)
	public ResponseEntity<ProblemDetail> invalidRefreshToken(InvalidRefreshTokenException ex) {
		return ProblemDetails.response(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", ex.getMessage());
	}

	@ExceptionHandler(EmailAlreadyExistsException.class)
	public ResponseEntity<ProblemDetail> emailExists(EmailAlreadyExistsException ex) {
		return ProblemDetails.response(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED", ex.getMessage());
	}

	@ExceptionHandler(EmailNotRegisteredException.class)
	public ResponseEntity<ProblemDetail> emailNotRegistered(EmailNotRegisteredException ex) {
		return ProblemDetails.response(HttpStatus.BAD_REQUEST, "EMAIL_NOT_REGISTERED", ex.getMessage());
	}

	@ExceptionHandler(InvalidOtpException.class)
	public ResponseEntity<ProblemDetail> invalidCode(InvalidOtpException ex) {
		return ProblemDetails.response(HttpStatus.BAD_REQUEST, "INVALID_CODE", ex.getMessage());
	}

	@ExceptionHandler(WeakPasswordException.class)
	public ResponseEntity<ProblemDetail> weakPassword(WeakPasswordException ex) {
		return ProblemDetails.response(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD", ex.getMessage());
	}

	@ExceptionHandler(TooManyRequestsException.class)
	public ResponseEntity<ProblemDetail> tooManyRequests(TooManyRequestsException ex) {
		long retryAfterSeconds = Math.max(1, (ex.getRetryAfter().toMillis() + 999) / 1000);
		ProblemDetail problem = ProblemDetails.of(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS", ex.getMessage());
		problem.setProperty("retryAfterSeconds", retryAfterSeconds);
		return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
				.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds))
				.contentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)
				.body(problem);
	}

	@ExceptionHandler(RoleAdminException.class)
	public ResponseEntity<ProblemDetail> roleAdmin(RoleAdminException ex) {
		return ProblemDetails.response(ex.getStatus(), ex.getCode(), ex.getMessage());
	}

	@ExceptionHandler(EmailRecipientRejectedException.class)
	public ResponseEntity<ProblemDetail> emailRejected(EmailRecipientRejectedException ex) {
		return ProblemDetails.response(HttpStatus.BAD_REQUEST, "EMAIL_REJECTED",
				"We couldn't deliver to this email address. Check it and try again.");
	}

	@ExceptionHandler(EmailSendException.class)
	public ResponseEntity<ProblemDetail> emailUnavailable(EmailSendException ex) {
		log.warn("Email not sent: {}", ex.getMessage()); // the email starter logged the details
		return ProblemDetails.response(HttpStatus.SERVICE_UNAVAILABLE, "EMAIL_UNAVAILABLE",
				"We couldn't send the email right now. Please try again in a few minutes.");
	}
}
