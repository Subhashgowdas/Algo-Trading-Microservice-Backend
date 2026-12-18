package com.algotrade.orderservice.trading;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.algotrade.security.web.ProblemDetails;

/** {@link TradingException} as problem+json with its {@code code}. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TradingExceptionHandler {

	@ExceptionHandler(TradingException.class)
	public ResponseEntity<ProblemDetail> handle(TradingException ex) {
		return ProblemDetails.response(ex.getStatus(), ex.getCode(), ex.getMessage());
	}
}
