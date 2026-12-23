package com.algotrade.marketdata.kite;

/** Why market data cannot be given; each reason is one HTTP status (see ApiExceptionHandler). */
public class MarketDataException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public enum Reason {
		/** Zerodha data is turned off in this service (app.kite.enabled=false). */
		OFF,
		/** The user has no Zerodha login today (or Kite refused it). */
		NOT_LOGGED_IN,
		/** Kite or broker-service did not answer, or answered something unreadable. */
		UNAVAILABLE,
		/** Kite's rate limit was hit. */
		RATE_LIMITED,
		/** The request itself is wrong. */
		INVALID,
		/** No such instrument, underlying or expiry. */
		NOT_FOUND,
		/** More than a limit allows (instruments per stream, streams per user). */
		LIMIT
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
