package com.algotrade.brokerservice.zerodha;

import java.time.LocalTime;
import java.time.ZoneId;

/**
 * Kite Connect v3 names used by the login and logout calls. Order, portfolio and quote names live in
 * order-service and market-data-service, which make those calls.
 */
public final class ZerodhaConstants {

	private ZerodhaConstants() {}

	public static final String BROKER_CODE = "ZERODHA";
	public static final String KITE_VERSION_HEADER = "X-Kite-Version";
	public static final String KITE_VERSION = "3";
	public static final String AUTH_TOKEN_PREFIX = "token ";

	/** The session: POST exchanges the request token, DELETE ends it. */
	public static final String SESSION_TOKEN_PATH = "/session/token";

	public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
	/** Kite access tokens stop working at 06:00 IST the next morning. */
	public static final LocalTime DAILY_RESET = LocalTime.of(6, 0);

	/** Query and form parameters. */
	public static final class Param {
		private Param() {}

		public static final String VERSION = "v";
		public static final String API_KEY = "api_key";
		public static final String REQUEST_TOKEN = "request_token";
		public static final String CHECKSUM = "checksum";
		public static final String REDIRECT_URI = "redirect_uri";
		public static final String REDIRECT_PARAMS = "redirect_params";
		public static final String STATE = "state";
		public static final String ACCESS_TOKEN = "access_token";
	}

	/** Response fields. */
	public static final class Field {
		private Field() {}

		public static final String DATA = "data";
		public static final String ERROR_TYPE = "error_type";
		public static final String MESSAGE = "message";
	}

	/** Kite's {@code error_type} values that a login or logout can return. */
	public static final class ErrorType {
		private ErrorType() {}

		public static final String TOKEN = "TokenException";
		public static final String NETWORK = "NetworkException";
		public static final String PERMISSION = "PermissionException";
		public static final String INPUT = "InputException";
	}
}
