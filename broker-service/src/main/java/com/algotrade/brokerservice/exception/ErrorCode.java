package com.algotrade.brokerservice.exception;

/**
 * Every error broker-service answers with: its category (for metrics and how the web app shows it)
 * and the HTTP status the REST layer returns.
 */
public enum ErrorCode {
	// ---------- Validation ----------
	VALIDATION_ERROR(Category.VALIDATION, 400),
	BROKER_NOT_FOUND(Category.VALIDATION, 404),
	/** The broker has no such call, e.g. no logout */
	UNSUPPORTED_OPERATION(Category.UNSUPPORTED, 501),
	// ---------- SEBI & Compliance ----------
	/** The broker refused a call that did not come from the SEBI-mandated whitelisted static IP */
	IP_NOT_WHITELISTED(Category.COMPLIANCE, 403),
	// ---------- Connectivity & Rate Limiting ----------
	/** The broker's rate limit (HTTP 429) */
	RATE_LIMIT_EXCEEDED(Category.RATE_LIMIT, 429),
	/** The broker is down, answers 5xx, or cannot be reached */
	BROKER_UNAVAILABLE(Category.CONNECTIVITY, 503),
	/** The broker did not answer in time */
	NETWORK_TIMEOUT(Category.CONNECTIVITY, 504),
	// ---------- Authentication ----------
	AUTHENTICATION_FAILED(Category.AUTH, 401),
	/** The daily access token has expired (Zerodha: at 06:00 IST) */
	SESSION_EXPIRED(Category.AUTH, 401),
	/** The broker login's state is missing, unknown, expired, reused or from another user: start the login again */
	BROKER_LOGIN_STATE_INVALID(Category.AUTH, 400),
	// ---------- General ----------
	INTERNAL_ERROR(Category.INTERNAL, 500),
	NOT_FOUND(Category.VALIDATION, 404),
	/** Someone else changed the same thing first (e.g. published a newer broker metadata version): reload and retry */
	CONFLICT(Category.VALIDATION, 409);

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

	ErrorCode(Category category, int defaultHttpStatus) {
		this.category = category;
		this.defaultHttpStatus = defaultHttpStatus;
	}

	public Category getCategory() {
		return category;
	}

	public int getDefaultHttpStatus() {
		return defaultHttpStatus;
	}
}
