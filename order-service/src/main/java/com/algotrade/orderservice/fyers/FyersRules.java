package com.algotrade.orderservice.fyers;

import java.util.Optional;

import com.algotrade.orderservice.broker.ExchangeRules;
import com.algotrade.orderservice.broker.InstrumentName;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Fyers's rules for an order, checked before anything is sent (fyers.in/api-docs/v3, Order Placement Guide):
 * the exchanges' own ({@link ExchangeRules}), DAY or IOC, no iceberg orders, nothing on BCD.
 */
final class FyersRules implements BrokerRules {

	private final Product equityProduct;

	/** @param equityProduct an equity plan's product when it names none (CNC or MTF) */
	FyersRules(Product equityProduct) {
		this.equityProduct = equityProduct;
	}

	@Override
	public Product defaultProduct(String instrument) {
		return ExchangeRules.defaultProduct(instrument, equityProduct);
	}

	@Override
	public OrderType stopType(String instrument) {
		return ExchangeRules.stopType(instrument);
	}

	@Override
	public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
		try {
			check(instrument, type, options, Integer.MAX_VALUE);
			return Optional.empty();
		} catch (IllegalArgumentException e) {
			return Optional.of("Fyers would refuse it: " + e.getMessage());
		}
	}

	/** @throws IllegalArgumentException with the rule it breaks */
	static void check(String instrument, OrderType type, OrderOptions options, int quantity) {
		Exchange exchange = InstrumentName.parse(instrument, "Fyers").exchange();
		if (exchange == Exchange.BCD) {
			throw new IllegalArgumentException("currency contracts of BSE are not offered.");
		}
		ExchangeRules.check(exchange, options, quantity);
		ExchangeRules.checkStopMarket(instrument, type);
		if (options.validity() == Validity.TTL) {
			throw new IllegalArgumentException("an order is DAY or IOC there, not valid for minutes (TTL).");
		}
		if (options.variety() == Variety.ICEBERG || options.icebergLegs() != null) {
			throw new IllegalArgumentException("iceberg orders are not offered.");
		}
		if (options.variety() == Variety.GTT) {
			throw new IllegalArgumentException("a GTT is a trigger kept at Fyers, not an order: it is placed as a GTT.");
		}
	}
}
