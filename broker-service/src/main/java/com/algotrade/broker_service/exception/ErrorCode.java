package com.algotrade.broker_service.exception;

/**
 * Enterprise-grade canonical error codes for all broker interactions.
 *
 * Each code carries:
 *  - category            : High-level domain grouping for metrics and UX routing
 *  - defaultHttpStatus   : Canonical HTTP status returned by the REST layer
 *  - tripsCircuitBreaker : True ONLY for broker-wide infrastructure faults
 *  - retryableOnRead     : True ONLY for transient faults on idempotent reads
 *
 * User errors (validation, expired token) MUST NOT trip the per-broker circuit
 * breaker, or one user's bad login would block the broker for everyone.
 */
public enum ErrorCode {

	// ---------- Validation ----------
	VALIDATION_ERROR(Category.VALIDATION, 400, false, false),
	/** A broker metadata dictionary has no mapping for the product */
	INVALID_PRODUCT(Category.VALIDATION, 400, false, false),
	BROKER_NOT_FOUND(Category.VALIDATION, 404, false, false),

	/** Broker does not support the requested feature or operation */
	UNSUPPORTED_OPERATION(Category.UNSUPPORTED, 501, false, false),

	// ---------- SEBI & Compliance ----------
	/** API request did not originate from the SEBI-mandated whitelisted Static IP */
	IP_NOT_WHITELISTED(Category.COMPLIANCE, 403, false, false),

	// ---------- Connectivity & Rate Limiting ----------
	/** The client-side order-rate limiter refused the call (exchange algo limits) */
	ALGO_RATE_LIMIT_EXCEEDED(Category.RATE_LIMIT, 429, false, false),

	/** Standard API rate-limit error (HTTP 429) */
	RATE_LIMIT_EXCEEDED(Category.RATE_LIMIT, 429, false, true),

	/** Broker upstream is down, returning 5xx, or unreachable */
	BROKER_UNAVAILABLE(Category.CONNECTIVITY, 503, true, true),

	/** Socket connect or read timeout communicating with broker */
	NETWORK_TIMEOUT(Category.CONNECTIVITY, 504, true, true),

	/** Fast-fail when the per-broker circuit breaker is open */
	CIRCUIT_BREAKER_OPEN(Category.CONNECTIVITY, 503, false, false),

	// ---------- Authentication ----------
	AUTHENTICATION_FAILED(Category.AUTH, 401, false, false),

	/** The daily access token has expired (typically resets at 6:00 AM IST) */
	SESSION_EXPIRED(Category.AUTH, 401, false, false),

	/** The broker login's state is missing, unknown, expired, reused or from another user: start the login again */
	BROKER_LOGIN_STATE_INVALID(Category.AUTH, 400, false, false),

	// ---------- General ----------
	INTERNAL_ERROR(Category.INTERNAL, 500, false, false),
	NOT_FOUND(Category.VALIDATION, 404, false, false),

	/** Someone else changed the same thing first (e.g. published a newer broker metadata version): reload and retry */
	CONFLICT(Category.VALIDATION, 409, false, false);

	public enum Category {
		VALIDATION,
		COMPLIANCE,
		AUTH,
		RATE_LIMIT,
		CONNECTIVITY,
		UNSUPPORTED,
		INTERNAL
	}

	private final Category category;
	private final int defaultHttpStatus;
	private final boolean tripsCircuitBreaker;
	private final boolean retryableOnRead;

	ErrorCode(Category category, int defaultHttpStatus, boolean tripsCircuitBreaker, boolean retryableOnRead) {
		this.category = category;
		this.defaultHttpStatus = defaultHttpStatus;
		this.tripsCircuitBreaker = tripsCircuitBreaker;
		this.retryableOnRead = retryableOnRead;
	}

	public Category getCategory() {
		return category;
	}

	public int getDefaultHttpStatus() {
		return defaultHttpStatus;
	}

	public boolean tripsCircuitBreaker() {
		return tripsCircuitBreaker;
	}

	public boolean isRetryableOnRead() {
		return retryableOnRead;
	}
}