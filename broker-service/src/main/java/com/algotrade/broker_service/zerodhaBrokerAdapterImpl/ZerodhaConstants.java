package com.algotrade.broker_service.zerodhaBrokerAdapterImpl;


import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Zerodha Kite Connect v3–specific wire protocol constants.
 * Strictly local to {@code zerodhaBrokerAdapterImpl}.
 */
public final class ZerodhaConstants {

	private ZerodhaConstants() {}

	public static final String BROKER_CODE = "ZERODHA";
	public static final String KITE_VERSION_HEADER = "X-Kite-Version";
	public static final String KITE_VERSION = "3";
	public static final String AUTH_TOKEN_PREFIX = "token ";

	public static final ZoneId IST_ZONE = ZoneId.of("Asia/Kolkata");
	public static final int DAILY_TOKEN_EXPIRY_HOUR_IST = 6;
	public static final DateTimeFormatter KITE_TIMESTAMP_FORMAT =
			DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	/** Path & query parameter names used by Kite Connect v3 endpoints. */
	public static final class Param {
		private Param() {}

		// OAuth & session
		public static final String VERSION = "v";
		public static final String API_KEY = "api_key";
		public static final String REQUEST_TOKEN = "request_token";
		public static final String CHECKSUM = "checksum";
		public static final String REDIRECT_URI = "redirect_uri";
		public static final String REDIRECT_PARAMS = "redirect_params";
		public static final String STATE = "state";
		public static final String ACCESS_TOKEN = "access_token";

		// Path variables
		public static final String VARIETY = "variety";
		public static final String ORDER_ID = "order_id";
		public static final String ID = "id";
		public static final String EXCHANGE = "exchange";

		// Order / modify / cancel / convert
		public static final String TRADINGSYMBOL = "tradingsymbol";
		public static final String TRANSACTION_TYPE = "transaction_type";
		public static final String ORDER_TYPE = "order_type";
		public static final String QUANTITY = "quantity";
		public static final String PRODUCT = "product";
		public static final String VALIDITY = "validity";
		public static final String VALIDITY_TTL = "validity_ttl";
		public static final String PRICE = "price";
		public static final String TRIGGER_PRICE = "trigger_price";
		public static final String DISCLOSED_QUANTITY = "disclosed_quantity";
		public static final String MARKET_PROTECTION = "market_protection";
		public static final String TAG = "tag";
		public static final String ICEBERG_LEGS = "iceberg_legs";
		public static final String ICEBERG_QUANTITY = "iceberg_quantity";
		public static final String AUCTION_NUMBER = "auction_number";
		public static final String AUTOSLICE = "autoslice";
		public static final String PARENT_ORDER_ID = "parent_order_id";
		public static final String POSITION_TYPE = "position_type";
		public static final String OLD_PRODUCT = "old_product";
		public static final String NEW_PRODUCT = "new_product";

		// GTT
		public static final String TYPE = "type";
		public static final String CONDITION = "condition";
		public static final String ORDERS = "orders";
		public static final String TRIGGER_VALUES = "trigger_values";
		public static final String LAST_PRICE = "last_price";

		// Market data
		public static final String QUOTE_INSTRUMENT = "i";
	}

	/** Response JSON field names returned by Kite Connect v3. */
	public static final class Field {
		private Field() {}

		public static final String DATA = "data";
		public static final String ERROR = "error";
		public static final String ERROR_TYPE = "error_type";
		public static final String MESSAGE = "message";
		public static final String CODE = "code";

		// Orders & Trades
		public static final String ORDER_ID = "order_id";
		public static final String EXCHANGE_ORDER_ID = "exchange_order_id";
		public static final String PARENT_ORDER_ID = "parent_order_id";
		public static final String TRADE_ID = "trade_id";
		public static final String INSTRUMENT_TOKEN = "instrument_token";
		public static final String FILLED_QUANTITY = "filled_quantity";
		public static final String PENDING_QUANTITY = "pending_quantity";
		public static final String CANCELLED_QUANTITY = "cancelled_quantity";
		public static final String AVERAGE_PRICE = "average_price";
		public static final String STATUS = "status";
		public static final String STATUS_MESSAGE = "status_message";
		public static final String ORDER_TIMESTAMP = "order_timestamp";
		public static final String EXCHANGE_TIMESTAMP = "exchange_timestamp";
		public static final String FILL_TIMESTAMP = "fill_timestamp";

		// GTT
		public static final String TRIGGER_ID = "trigger_id";
		public static final String CREATED_AT = "created_at";
		public static final String UPDATED_AT = "updated_at";
		public static final String EXPIRES_AT = "expires_at";

		// Positions & Holdings
		public static final String NET = "net";
		public static final String BUY_QUANTITY = "buy_quantity";
		public static final String SELL_QUANTITY = "sell_quantity";
		public static final String OVERNIGHT_QUANTITY = "overnight_quantity";
		public static final String DAY_BUY_QUANTITY = "day_buy_quantity";
		public static final String DAY_SELL_QUANTITY = "day_sell_quantity";
		public static final String BUY_PRICE = "buy_price";
		public static final String SELL_PRICE = "sell_price";
		public static final String BUY_VALUE = "buy_value";
		public static final String SELL_VALUE = "sell_value";
		public static final String VALUE = "value";
		public static final String CLOSE_PRICE = "close_price";
		public static final String M2M = "m2m";
		public static final String PNL = "pnl";
		public static final String REALISED = "realised";
		public static final String UNREALISED = "unrealised";
		public static final String MULTIPLIER = "multiplier";
		public static final String ISIN = "isin";
		public static final String T1_QUANTITY = "t1_quantity";
		public static final String USED_QUANTITY = "used_quantity";
		public static final String COLLATERAL_QUANTITY = "collateral_quantity";
		public static final String AUTHORISED_QUANTITY = "authorised_quantity";
		public static final String DAY_CHANGE = "day_change";
		public static final String DAY_CHANGE_PERCENTAGE = "day_change_percentage";
		public static final String COLLATERAL_TYPE = "collateral_type";
		public static final String DISCREPANCY = "discrepancy";

		// Margins / Funds
		public static final String ENABLED = "enabled";
		public static final String AVAILABLE = "available";
		public static final String UTILISED = "utilised";
		public static final String CASH = "cash";
		public static final String LIVE_BALANCE = "live_balance";
		public static final String OPENING_BALANCE = "opening_balance";
		public static final String INTRADAY_PAYIN = "intraday_payin";
		public static final String COLLATERAL = "collateral";
		public static final String ADHOC_MARGIN = "adhoc_margin";
		public static final String DEBITS = "debits";
		public static final String PAYOUT = "payout";
		public static final String SPAN = "span";
		public static final String EXPOSURE = "exposure";
		public static final String DELIVERY = "delivery";
		public static final String OPTION_PREMIUM = "option_premium";
		public static final String HOLDING_SALES = "holding_sales";
		public static final String TURNOVER = "turnover";
		public static final String M2M_REALISED = "m2m_realised";
		public static final String M2M_UNREALISED = "m2m_unrealised";

		// Quotes & Depth
		public static final String DEPTH = "depth";
		public static final String BUY = "buy";
		public static final String SELL = "sell";
		public static final String OHLC = "ohlc";
		public static final String OPEN = "open";
		public static final String HIGH = "high";
		public static final String LOW = "low";
		public static final String CLOSE = "close";
		public static final String LAST_QUANTITY = "last_quantity";
		public static final String VOLUME = "volume";
		public static final String NET_CHANGE = "net_change";
		public static final String LOWER_CIRCUIT_LIMIT = "lower_circuit_limit";
		public static final String UPPER_CIRCUIT_LIMIT = "upper_circuit_limit";
		public static final String OI = "oi";
		public static final String OI_DAY_HIGH = "oi_day_high";
		public static final String OI_DAY_LOW = "oi_day_low";
		public static final String LAST_TRADE_TIME = "last_trade_time";
		public static final String TIMESTAMP = "timestamp";

		// Profile
		public static final String USER_ID = "user_id";
		public static final String USER_NAME = "user_name";
		public static final String USER_SHORTNAME = "user_shortname";
		public static final String EMAIL = "email";
		public static final String USER_TYPE = "user_type";
		public static final String AVATAR_URL = "avatar_url";
		public static final String EXCHANGES = "exchanges";
		public static final String PRODUCTS = "products";
		public static final String ORDER_TYPES = "order_types";
	}

	/** Kite Connect v3 {@code error_type} values. */
	public static final class ErrorType {
		private ErrorType() {}

		public static final String TOKEN = "TokenException";
		public static final String MARGIN = "MarginException";
		public static final String DATA = "DataException";
		public static final String NETWORK = "NetworkException";
		public static final String PERMISSION = "PermissionException";
		public static final String INPUT = "InputException";
		public static final String ORDER = "OrderException";
	}
}