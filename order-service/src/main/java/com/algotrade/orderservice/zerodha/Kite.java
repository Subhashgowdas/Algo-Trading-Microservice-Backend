package com.algotrade.orderservice.zerodha;

import java.math.BigDecimal;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.trading.OrderType;

/** Kite Connect's field names and values, written once (kite.trade/docs/connect/v3). */
final class Kite {

	private Kite() {}

	// fields
	static final String EXCHANGE = "exchange";
	static final String TRADINGSYMBOL = "tradingsymbol";
	static final String TRANSACTION_TYPE = "transaction_type";
	static final String QUANTITY = "quantity";
	static final String PRODUCT = "product";
	static final String ORDER_TYPE = "order_type";
	static final String PRICE = "price";
	static final String TRIGGER_PRICE = "trigger_price";
	static final String ORDER_ID = "order_id";
	static final String STATUS = "status";
	static final String TAG = "tag";

	// error types
	static final String TOKEN_EXCEPTION = "TokenException";
	static final String INPUT_EXCEPTION = "InputException";

	// statuses
	static final String AMO_RECEIVED = "AMO REQ RECEIVED";

	/** Kite's name for an order type: SL_M is "SL-M", the rest as they are. */
	static String orderType(OrderType type) {
		return type == OrderType.SL_M ? "SL-M" : type.name();
	}

	/** EXCHANGE:SYMBOL of a position, holding or order; null when either part is missing. */
	static String instrument(JsonNode node) {
		String exchange = KiteClient.text(node.path(EXCHANGE));
		String symbol = KiteClient.text(node.path(TRADINGSYMBOL));
		return exchange == null || symbol == null ? null : exchange + ":" + symbol;
	}

	/** A positive number Kite sent, or null (missing, not a number, zero or less). */
	static BigDecimal positive(JsonNode node) {
		String text = KiteClient.text(node);
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			BigDecimal value = new BigDecimal(text);
			return value.signum() > 0 ? value : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** A number Kite sent as a JSON number, or null. */
	static BigDecimal number(JsonNode node) {
		return node.isNumber() ? new BigDecimal(node.asString()) : null;
	}

	/** A price as Kite takes it; throws with {@code missing} when there is none. */
	static String price(BigDecimal price, String missing) {
		if (price == null || price.signum() <= 0) {
			throw new IllegalArgumentException(missing);
		}
		return price.stripTrailingZeros().toPlainString();
	}
}
