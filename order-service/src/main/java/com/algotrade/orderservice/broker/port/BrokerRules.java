package com.algotrade.orderservice.broker.port;

import java.util.Optional;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.trading.OrderType;

/**
 * A broker's own rules for an order, beyond the lists in its profile: checked when a plan is made,
 * so a plan never waits on an order its broker would refuse.
 */
public interface BrokerRules {

	/** Why the broker would refuse such an order (e.g. a product its exchange does not have), or empty. */
	Optional<String> refusal(String instrument, OrderType type, OrderOptions options);

	/**
	 * How a position's stop is sent for the instrument: SL_M (a market order once triggered), or SL where its
	 * exchange takes no SL_M; AlgoTrade then sets the limit a little beyond the trigger, to fill in a fast move.
	 */
	default OrderType stopType(String instrument) {
		return OrderType.SL_M;
	}

	/** The product a plan uses when it names none. */
	Product defaultProduct(String instrument);
}
