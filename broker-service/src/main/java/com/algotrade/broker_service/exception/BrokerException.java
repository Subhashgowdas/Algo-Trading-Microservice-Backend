package com.algotrade.broker_service.exception;

import java.util.Objects;

/**
 * Enterprise-grade canonical exception thrown across broker-service layers.
 *
 * Carries a non-null {@link ErrorCode}, optional broker identifier, raw broker
 * error metadata, correlation ID, HTTP status, and root cause so Resilience4j,
 * observability metrics, and REST exception handlers can react consistently.
 */
public class BrokerException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final ErrorCode errorCode;
	private final String brokerCode;        // Canonical broker code (e.g., "ZERODHA", "UPSTOX")
	private final String brokerErrorCode;   // Broker's internal code (e.g., "OrderException", "DH-902")
	private final String brokerRawMessage;  // Raw broker error payload or message for debugging
	private final String correlationId;     // Request/order tag or trace ID for multi-leg tracking
	private final Integer httpStatusCode;   // Upstream HTTP status code if applicable (429, 500, etc.)

	public BrokerException(ErrorCode errorCode, String userMessage) {
		this(errorCode, userMessage, null, null, null, null, null, null);
	}

	public BrokerException(ErrorCode errorCode, String userMessage, Throwable cause) {
		this(errorCode, userMessage, null, null, null, null, null, cause);
	}

	public BrokerException(
			ErrorCode errorCode,
			String userMessage,
			String brokerErrorCode,
			String brokerRawMessage,
			String correlationId,
			Integer httpStatusCode) {
		this(errorCode, userMessage, null, brokerErrorCode, brokerRawMessage, correlationId, httpStatusCode, null);
	}

	public BrokerException(
			ErrorCode errorCode,
			String userMessage,
			String brokerCode,
			String brokerErrorCode,
			String brokerRawMessage,
			String correlationId,
			Integer httpStatusCode,
			Throwable cause) {
		super(userMessage, cause);
		this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
		this.brokerCode = brokerCode;
		this.brokerErrorCode = brokerErrorCode;
		this.brokerRawMessage = brokerRawMessage;
		this.correlationId = correlationId;
		this.httpStatusCode = httpStatusCode;
	}

	public ErrorCode getErrorCode() {
		return errorCode;
	}

	public String getBrokerCode() {
		return brokerCode;
	}

	public String getBrokerErrorCode() {
		return brokerErrorCode;
	}

	public String getBrokerRawMessage() {
		return brokerRawMessage;
	}

	public String getCorrelationId() {
		return correlationId;
	}

	public Integer getHttpStatusCode() {
		return httpStatusCode;
	}

	/**
	 * Convenience predicate for Resilience4j CircuitBreaker recordExceptionPredicate.
	 */
	public boolean tripsCircuitBreaker() {
		return errorCode.tripsCircuitBreaker();
	}

	/**
	 * Convenience predicate for Resilience4j Retry retryOnExceptionPredicate (reads only).
	 */
	public boolean isRetryableOnRead() {
		return errorCode.isRetryableOnRead();
	}

	/**
	 * Resolves the canonical HTTP status to return to callers when mapping to REST responses.
	 */
	public int getResolvedHttpStatus() {
		return errorCode.getDefaultHttpStatus();
	}

	public static Builder builder(ErrorCode errorCode, String userMessage) {
		return new Builder(errorCode, userMessage);
	}

	@Override
	public String toString() {
		return String.format(
				"BrokerException[code=%s, category=%s, broker=%s, brokerCode='%s', http=%s, correlationId='%s', message='%s', brokerRaw='%s']",
				errorCode, errorCode.getCategory(), brokerCode, brokerErrorCode,
				httpStatusCode, correlationId, getMessage(), brokerRawMessage
		);
	}

	public static final class Builder {
		private final ErrorCode errorCode;
		private final String userMessage;
		private String brokerCode;
		private String brokerErrorCode;
		private String brokerRawMessage;
		private String correlationId;
		private Integer httpStatusCode;
		private Throwable cause;

		private Builder(ErrorCode errorCode, String userMessage) {
			this.errorCode = Objects.requireNonNull(errorCode, "errorCode must not be null");
			this.userMessage = userMessage;
		}

		public Builder brokerCode(String brokerCode) {
			this.brokerCode = brokerCode;
			return this;
		}

		public Builder brokerErrorCode(String brokerErrorCode) {
			this.brokerErrorCode = brokerErrorCode;
			return this;
		}

		public Builder brokerRawMessage(String brokerRawMessage) {
			this.brokerRawMessage = brokerRawMessage;
			return this;
		}

		public Builder correlationId(String correlationId) {
			this.correlationId = correlationId;
			return this;
		}

		public Builder httpStatusCode(Integer httpStatusCode) {
			this.httpStatusCode = httpStatusCode;
			return this;
		}

		public Builder cause(Throwable cause) {
			this.cause = cause;
			return this;
		}

		public BrokerException build() {
			return new BrokerException(
					errorCode,
					userMessage,
					brokerCode,
					brokerErrorCode,
					brokerRawMessage,
					correlationId,
					httpStatusCode,
					cause
			);
		}
	}
}