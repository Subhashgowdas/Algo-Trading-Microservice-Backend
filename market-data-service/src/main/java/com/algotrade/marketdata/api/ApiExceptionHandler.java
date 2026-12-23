package com.algotrade.marketdata.api;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.security.web.ProblemDetails;

/**
 * Why market data could not be given, as a ProblemDetail with a code:
 * ZERODHA_DATA_OFF 503, BROKER_LOGIN_NEEDED 409, BROKER_UNAVAILABLE 503, BROKER_RATE_LIMITED 429,
 * INVALID_REQUEST 400, NOT_FOUND 404, LIMIT_REACHED 429. Everything else is the security
 * starter's CommonExceptionHandler.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiExceptionHandler {

	@ExceptionHandler(MarketDataException.class)
	public ResponseEntity<ProblemDetail> marketData(MarketDataException e) {
		return ProblemDetails.response(status(e.reason()), code(e.reason()), e.getMessage());
	}

	@ExceptionHandler(IllegalArgumentException.class)
	public ResponseEntity<ProblemDetail> invalid(IllegalArgumentException e) {
		return ProblemDetails.response(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage());
	}

	static HttpStatus status(MarketDataException.Reason reason) {
		return switch (reason) {
			case OFF, UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
			case NOT_LOGGED_IN -> HttpStatus.CONFLICT;
			case RATE_LIMITED, LIMIT -> HttpStatus.TOO_MANY_REQUESTS;
			case INVALID -> HttpStatus.BAD_REQUEST;
			case NOT_FOUND -> HttpStatus.NOT_FOUND;
		};
	}

	static String code(MarketDataException.Reason reason) {
		return switch (reason) {
			case OFF -> "ZERODHA_DATA_OFF";
			case NOT_LOGGED_IN -> "BROKER_LOGIN_NEEDED";
			case UNAVAILABLE -> "BROKER_UNAVAILABLE";
			case RATE_LIMITED -> "BROKER_RATE_LIMITED";
			case INVALID -> "INVALID_REQUEST";
			case NOT_FOUND -> "NOT_FOUND";
			case LIMIT -> "LIMIT_REACHED";
		};
	}
}
