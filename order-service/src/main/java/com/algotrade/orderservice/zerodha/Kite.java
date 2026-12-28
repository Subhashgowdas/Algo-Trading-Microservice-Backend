package com.algotrade.orderservice.zerodha;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerJson;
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

	// statuses
	static final String AMO_RECEIVED = "AMO REQ RECEIVED";
	/** At the exchange, waiting for its price. */
	static final String OPEN = "OPEN";

	/** Kite's name for an order type: SL_M is "SL-M", the rest as they are. */
	static String orderType(OrderType type) {
		return type == OrderType.SL_M ? "SL-M" : type.name();
	}

	/** EXCHANGE:SYMBOL of a position, holding or order; null when either part is missing. */
	static String instrument(JsonNode node) {
		String exchange = BrokerJson.text(node.path(EXCHANGE));
		String symbol = BrokerJson.text(node.path(TRADINGSYMBOL));
		return exchange == null || symbol == null ? null : exchange + ":" + symbol;
	}
}
