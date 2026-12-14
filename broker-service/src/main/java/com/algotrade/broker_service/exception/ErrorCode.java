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
 * Business/user rejections (margin, validation, expired token, RMS blocks) MUST
 * NOT trip the per-broker circuit breaker, or one user's rejected order would
 * block trading for all other users on that broker.
 */
public enum ErrorCode {

	// ---------- Order Placement & Validation ----------
	VALIDATION_ERROR(Category.VALIDATION, 400, false, false),
	ORDER_REJECTED(Category.ORDER, 422, false, false),
	ORDER_NOT_FOUND(Category.ORDER, 404, false, false),
	PRICE_OUT_OF_RANGE(Category.VALIDATION, 400, false, false),
	INSUFFICIENT_MARGIN(Category.RMS, 422, false, false),
	SYMBOL_NOT_FOUND(Category.VALIDATION, 404, false, false),
	INVALID_QUANTITY(Category.VALIDATION, 400, false, false),
	INVALID_PRODUCT(Category.VALIDATION, 400, false, false),
	BROKER_NOT_FOUND(Category.VALIDATION, 404, false, false),
	MODIFICATION_NOT_ALLOWED(Category.ORDER, 422, false, false),

	/** The order size exceeds the exchange freeze limit; requires iceberg/slicing */
	FREEZE_QUANTITY_EXCEEDED(Category.VALIDATION, 422, false, false),

	/** The trading segment (e.g., NFO, MCX) is not enabled for the user's account */
	SEGMENT_NOT_ENABLED(Category.RMS, 403, false, false),

	/** Broker RMS blocked buying far Out-Of-The-Money (OTM) options */
	OUT_OF_MONEY_BLOCKED(Category.RMS, 422, false, false),

	/** Broker does not support the requested feature or operation */
	UNSUPPORTED_OPERATION(Category.UNSUPPORTED, 501, false, false),

	// ---------- Position & RMS ----------
	POSITION_CONVERSION_FAILED(Category.ORDER, 422, false, false),
	POSITION_NOT_FOUND(Category.ORDER, 404, false, false),
	RMS_BLOCKED(Category.RMS, 403, false, false),

	/** CDSL TPIN/OTP authorisation is required to sell delivery holdings (typically HTTP 428) */
	CDSL_AUTHORISATION_REQUIRED(Category.COMPLIANCE, 428, false, false),

	// ---------- SEBI & Compliance ----------
	/** API request did not originate from the SEBI-mandated whitelisted Static IP */
	IP_NOT_WHITELISTED(Category.COMPLIANCE, 403, false, false),

	/** Algo order firing exceeded exchange limits (e.g., > 10 or 20 orders/sec) */
	ALGO_RATE_LIMIT_EXCEEDED(Category.RATE_LIMIT, 429, false, false),

	// ---------- GTT / Conditional Orders ----------
	GTT_REJECTED(Category.ORDER, 422, false, false),
	GTT_NOT_FOUND(Category.ORDER, 404, false, false),
	GTT_CANCELLATION_FAILED(Category.ORDER, 422, false, false),

	// ---------- Connectivity & Rate Limiting ----------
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

	/** Invalid TOTP or 2FA failure during automated login */
	INVALID_TOTP(Category.AUTH, 401, false, false),

	// ---------- Data ----------
	QUOTE_NOT_AVAILABLE(Category.DATA, 404, false, false),
	HISTORICAL_DATA_UNAVAILABLE(Category.DATA, 404, false, false),

	// ---------- General ----------
	INTERNAL_ERROR(Category.INTERNAL, 500, false, false),
	NOT_FOUND(Category.VALIDATION, 404, false, false),

	/** Someone else changed the same thing first (e.g. published a newer broker metadata version): reload and retry */
	CONFLICT(Category.VALIDATION, 409, false, false);

	public enum Category {
		VALIDATION,
		ORDER,
		RMS,
		COMPLIANCE,
		AUTH,
		RATE_LIMIT,
		CONNECTIVITY,
		DATA,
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