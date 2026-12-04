package com.algotrade.broker_service.brokerAdapter.core;


/**
 * Shared canonical constants and {@code broker_metadata} lookup keys used
 * across all broker adapters (Zerodha, Upstox, Dhan, Fyers, Angel One, Paper).
 *
 * Eliminates raw string literals on the hot path and catches key typos at compile time.
 */
public final class GenericBrokerMetadata {

	private GenericBrokerMetadata() {}

	/** Top-level keys in {@code broker_metadata.endpoints}. */
	public static final class EndpointGroup {
		private EndpointGroup() {}

		public static final String AUTH = "auth";
		public static final String ORDERS = "orders";
		public static final String PORTFOLIO = "portfolio";
		public static final String GTT = "gtt";
		public static final String MARKET_DATA = "market_data";
	}

	/** Action keys nested under each group in {@code broker_metadata.endpoints}. */
	public static final class EndpointAction {
		private EndpointAction() {}

		// auth
		public static final String TOKEN_EXCHANGE = "token_exchange";
		public static final String LOGOUT = "logout";
		public static final String PROFILE = "profile";
		public static final String MARGINS_ALL = "margins_all";
		public static final String MARGINS_SEGMENT = "margins_segment";

		// orders
		public static final String PLACE = "place";
		public static final String MODIFY = "modify";
		public static final String CANCEL = "cancel";
		public static final String ORDER_BOOK = "order_book";
		public static final String HISTORY = "history";
		public static final String TRADES_ALL = "trades_all";
		public static final String TRADES_BY_ORDER = "trades_by_order";

		// portfolio
		public static final String HOLDINGS = "holdings";
		public static final String POSITIONS = "positions";
		public static final String CONVERT_POSITION = "convert_position";

		// gtt
		public static final String LIST = "list";
		public static final String GET_SINGLE = "get_single";
		public static final String DELETE = "delete";

		// market_data
		public static final String QUOTE = "quote";
		public static final String OHLC = "ohlc";
		public static final String LTP = "ltp";
		public static final String INSTRUMENTS_ALL = "instruments_all";
		public static final String INSTRUMENTS_EXCHANGE = "instruments_exchange";
		public static final String HISTORICAL = "historical";
	}

	/** Category keys in {@code broker_metadata.dictionary}. */
	public static final class Dictionary {
		private Dictionary() {}

		public static final String EXCHANGES = "exchanges";
		public static final String EXCHANGE_SEGMENTS = "exchangeSegments";
		public static final String SEGMENTS = "segments";
		public static final String TRANSACTION_TYPES = "transactionTypes";
		public static final String POSITION_TYPES = "positionTypes";
		public static final String PRODUCTS = "products";
		public static final String ORDER_TYPES = "orderTypes";
		public static final String VARIETIES = "varieties";
		public static final String VALIDITIES = "validities";
		public static final String GTT_TYPES = "gttTypes";
	}

	/** Canonical platform order & GTT statuses. */
	public static final class Status {
		private Status() {}

		public static final String OPEN = "OPEN";
		public static final String COMPLETE = "COMPLETE";
		public static final String PART_TRADED = "PART_TRADED";
		public static final String REJECTED = "REJECTED";
		public static final String CANCELLED = "CANCELLED";
		public static final String ACTIVE = "ACTIVE";
		public static final String DELETED = "DELETED";
	}

	/** Canonical position classifications. */
	public static final class PositionType {
		private PositionType() {}

		public static final String LONG = "LONG";
		public static final String SHORT = "SHORT";
		public static final String CLOSED = "CLOSED";
	}

	/** Canonical product & instrument type identifiers. */
	public static final class Canonical {
		private Canonical() {}

		public static final String PRODUCT_CNC = "CNC";
		public static final String PRODUCT_MTF = "MTF";

		public static final String INSTRUMENT_FUT = "FUT";
		public static final String INSTRUMENT_CE = "CE";
		public static final String INSTRUMENT_PE = "PE";
	}
}