package com.algotrade.orderservice.fyers;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/** Fyers API v3's field names and values, written once (fyers.in/api-docs/v3). */
final class Fyers {

	static final String ID = "id";
	static final String SYMBOL = "symbol";
	static final String QUANTITY = "qty";
	static final String TYPE = "type";
	static final String SIDE = "side";
	static final String PRODUCT_TYPE = "productType";
	static final String LIMIT_PRICE = "limitPrice";
	static final String STOP_PRICE = "stopPrice";
	static final String ORDER_TAG = "orderTag";
	static final String EXCHANGE = "exchange";
	static final String SEGMENT = "segment";
	static final String ORDER_BOOK = "orderBook";

	/** Fyers writes this before a tag an app gave; its own tags begin with 2:. */
	static final String OUR_TAG = "1:";
	/** What the tag of an order a GTT placed begins with. */
	static final String GTT_TAG = OUR_TAG + "GTT";

	/** Positions, holdings and orders in other products (cover, bracket) are not AlgoTrade's. */
	private static final Map<Product, String> PRODUCTS = Map.of(Product.CNC, "CNC", Product.MIS, "INTRADAY",
			Product.NRML, "MARGIN", Product.MTF, "MTF");

	private Fyers() {}

	static int type(OrderType type) {
		return switch (type) {
			case LIMIT -> 1;
			case MARKET -> 2;
			case SL_M -> 3;
			case SL -> 4;
		};
	}

	static int side(OrderSide side) {
		return side == OrderSide.BUY ? 1 : -1;
	}

	static String product(Product product) {
		return PRODUCTS.get(product);
	}

	static Optional<Product> product(String fyers) {
		return PRODUCTS.entrySet().stream().filter(e -> e.getValue().equals(fyers)).map(Map.Entry::getKey).findFirst();
	}

	/** A price as JSON takes it, or 0: "none" to Fyers. */
	static BigDecimal price(BigDecimal price) {
		return price == null || price.signum() <= 0 ? BigDecimal.ZERO : price.stripTrailingZeros();
	}

	/** A price the order cannot go without. */
	static BigDecimal price(BigDecimal price, String missing) {
		return new BigDecimal(BrokerJson.price(price, missing));
	}

	/** The first of these fields that is there: the order book and the socket name the same things differently. */
	static JsonNode either(JsonNode node, String name, String other) {
		JsonNode found = node.path(name);
		return found.isMissingNode() ? node.path(other) : found;
	}
}
