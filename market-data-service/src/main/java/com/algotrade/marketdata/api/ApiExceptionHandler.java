package com.algotrade.marketdata.api;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.security.web.ProblemDetails;

/**
 * Why market data could not be given, as a ProblemDetail with the {@link Reason}'s status and
 * code. Everything else is the security starter's CommonExceptionHandler.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiExceptionHandler {

	@ExceptionHandler(MarketDataException.class)
	public ResponseEntity<ProblemDetail> marketData(MarketDataException e) {
		return ProblemDetails.response(e.reason().status(), e.reason().code(), e.getMessage());
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ProblemDetail> invalid(IllegalArgumentException e) {
		Reason invalid = Reason.INVALID;
		return ProblemDetails.response(invalid.status(), invalid.code(), e.getMessage());
	}
}
