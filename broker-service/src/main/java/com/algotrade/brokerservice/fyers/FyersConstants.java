package com.algotrade.brokerservice.fyers;

import java.time.LocalTime;
import java.time.ZoneId;

/**
 * Fyers API v3 names used by the login and logout calls. Order and portfolio names live in order-service, prices
 * in market-data-service, which make those calls.
 */
public final class FyersConstants {

	private FyersConstants() {}

	public static final String BROKER_CODE = "FYERS";

	/** The session: the login page's code is exchanged here. */
	public static final String VALIDATE_PATH = "/validate-authcode";
	public static final String LOGOUT_PATH = "/logout";

	public static final ZoneId IST = ZoneId.of("Asia/Kolkata");

	/** Fyers access tokens stop working at 06:30 IST the next morning. */
	public static final LocalTime DAILY_RESET = LocalTime.of(6, 30);

	public static final String STATUS_OK = "ok";
	public static final String RESPONSE_TYPE = "code";
	public static final String GRANT_TYPE = "authorization_code";

	/** Query parameters and body fields. */
	public static final class Param {

		private Param() {}

		public static final String CLIENT_ID = "client_id";
		public static final String REDIRECT_URI = "redirect_uri";
		public static final String RESPONSE_TYPE = "response_type";
		public static final String STATE = "state";
		public static final String GRANT_TYPE = "grant_type";
		public static final String APP_ID_HASH = "appIdHash";
		public static final String CODE = "code";
	}

	/** Response fields. */
	public static final class Field {

		private Field() {}

		public static final String STATUS = "s";
		public static final String CODE = "code";
		public static final String MESSAGE = "message";
		public static final String ACCESS_TOKEN = "access_token";
	}

	/** Fyers' error codes that a login or logout can return (the API's common error codes). */
	public static final class ErrorNumber {

		private ErrorNumber() {}

		public static final int TOKEN_EXPIRED = -8;
		public static final int TOKEN_INVALID = -15;
		public static final int TOKEN_NOT_AUTHENTICATED = -16;
		public static final int TOKEN_REFUSED = -17;
		public static final int INVALID_INPUT = -50;
		public static final int APP_ID_INVALID = -352;
		public static final int STANDARD_LIMIT = -360;
		public static final int RATE_LIMIT = -429;
	}
}
