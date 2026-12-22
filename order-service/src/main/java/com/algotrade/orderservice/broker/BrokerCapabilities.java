package com.algotrade.orderservice.broker;

import java.util.Optional;
import java.util.Set;

import com.algotrade.orderservice.trading.OrderType;

/**
 * What a broker can do. The ticket and the plan checks read this, so nobody is offered what the
 * broker cannot do; a plan asking for more is refused before anything is decided.
 *
 * @param orderTypes order types the broker accepts
 * @param varieties  varieties it accepts
 * @param products   products it accepts
 * @param validities validities it accepts
 * @param simulated  true for the paper broker: no real money moves
 */
public record BrokerCapabilities(Set<OrderType> orderTypes, Set<Variety> varieties, Set<Product> products,
		Set<Validity> validities, boolean simulated) {

	public BrokerCapabilities {
		orderTypes = Set.copyOf(orderTypes);
		varieties = Set.copyOf(varieties);
		products = Set.copyOf(products);
		validities = Set.copyOf(validities);
	}

	/** Why this broker cannot take the order, or empty when it can. */
	public Optional<String> refusal(String broker, OrderType type, OrderOptions options) {
		if (!orderTypes.contains(type)) {
			return Optional.of(broker + " does not take " + type + " orders.");
		}
		if (!varieties.contains(options.variety())) {
			return Optional.of(broker + " does not take " + options.variety() + " orders.");
		}
		if (!products.contains(options.product())) {
			return Optional.of(broker + " does not take the " + options.product() + " product.");
		}
		if (!validities.contains(options.validity())) {
			return Optional.of(broker + " does not take " + options.validity() + " validity.");
		}
		return Optional.empty();
	}
}
