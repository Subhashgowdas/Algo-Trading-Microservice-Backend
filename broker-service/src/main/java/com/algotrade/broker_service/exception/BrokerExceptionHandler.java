package com.algotrade.broker_service.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.algotrade.security.web.ProblemDetails;

/**
 * {@link BrokerException} as problem+json: {@code code} is the {@link ErrorCode} name (e.g.
 * {@code SESSION_EXPIRED}), plus {@code category}, {@code brokerCode} and {@code correlationId}
 * when known. Raw broker payloads and secrets are never included.
 * <p>
 * Validation, malformed JSON, unknown routes and unexpected errors are handled by the security
 * starter's CommonExceptionHandler, which runs after this one; so no catch-all here.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class BrokerExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(BrokerExceptionHandler.class);

	@ExceptionHandler(BrokerException.class)
	public ResponseEntity<ProblemDetail> handleBrokerException(BrokerException ex) {
		int status = ex.getResolvedHttpStatus();
		if (status >= 500) {
			log.error("BrokerException [{}]: {}", ex.getErrorCode(), ex, ex);
		} else {
			log.warn("BrokerException [{}]: broker={}, correlationId={}, msg={}",
					ex.getErrorCode(), ex.getBrokerCode(), ex.getCorrelationId(), ex.getMessage());
		}

		ProblemDetail problem = ProblemDetails.of(HttpStatusCode.valueOf(status), ex.getErrorCode().name(),
				status >= 500 && ex.getMessage() == null ? HttpStatus.valueOf(status).getReasonPhrase() : ex.getMessage());
		problem.setProperty("category", ex.getErrorCode().getCategory().name());
		if (ex.getBrokerCode() != null) {
			problem.setProperty("brokerCode", ex.getBrokerCode());
		}
		if (ex.getCorrelationId() != null) {
			problem.setProperty("correlationId", ex.getCorrelationId());
		}
		return ProblemDetails.response(problem);
	}
}
