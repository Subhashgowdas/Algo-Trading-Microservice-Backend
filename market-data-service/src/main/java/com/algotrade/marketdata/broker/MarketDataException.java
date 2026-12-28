package com.algotrade.marketdata.broker;

import org.springframework.http.HttpStatus;

/** Why market data cannot be given; each reason is one HTTP status and the code the client sees. */
public class MarketDataException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public enum Reason {
		/** The broker's data is turned off in this service. */
		OFF(HttpStatus.SERVICE_UNAVAILABLE, "MARKET_DATA_OFF"),
		/** The user has no login to the broker today (or the broker refused it). */
		NOT_LOGGED_IN(HttpStatus.CONFLICT, "BROKER_LOGIN_NEEDED"),
		/** The broker or broker-service did not answer, or answered something unreadable. */
		UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "BROKER_UNAVAILABLE"),
		/** The broker's request limit is reached. */
		RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "BROKER_RATE_LIMITED"),
		/** The request itself is wrong. */
		INVALID(HttpStatus.BAD_REQUEST, "INVALID_REQUEST"),
		/** No such instrument, underlying or expiry. */
		NOT_FOUND(HttpStatus.NOT_FOUND, "NOT_FOUND"),
		/** More than a limit allows (instruments per stream, streams per user). */
		LIMIT(HttpStatus.TOO_MANY_REQUESTS, "LIMIT_REACHED");

		private final HttpStatus status;
		private final String code;

		Reason(HttpStatus status, String code) {
			this.status = status;
			this.code = code;
		}

		public HttpStatus status() {
			return status;
		}

		/** The code the client sees, e.g. BROKER_LOGIN_NEEDED. */
		public String code() {
			return code;
		}
	}

	private final Reason reason;

	public MarketDataException(Reason reason, String message) {
		super(message);
		this.reason = reason;
	}

	public Reason reason() {
		return reason;
	}

	public static MarketDataException invalid(String message) {
		return new MarketDataException(Reason.INVALID, message);
	}

	public static MarketDataException notFound(String message) {
		return new MarketDataException(Reason.NOT_FOUND, message);
	}
}
