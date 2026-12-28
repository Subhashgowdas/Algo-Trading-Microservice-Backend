package com.algotrade.orderservice.fyers;

import java.time.Clock;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerRoute;
import com.algotrade.orderservice.broker.http.DirectRoute;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.updates.BrokerOrderUpdates;
import com.algotrade.orderservice.instruments.InstrumentCatalog;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Fyers through its API v3, put together: {@link FyersOrders}, {@link FyersRules}, {@link FyersAccount},
 * {@link FyersGtt} and {@link FyersConversion} over one {@link BrokerRoute}, with prices from
 * market-data-service. Nothing outside this package sees Fyers.
 */
public final class FyersBroker {

	public static final String CODE = "FYERS";

	private final FyersProperties properties;
	private final FyersOrders orders;
	private final Broker broker;

	/** Straight to Fyers with the user's session. */
	public FyersBroker(FyersProperties properties, BrokerSessions sessions, BrokerPrices prices, InstrumentCatalog catalog,
			Clock clock) {
		this(properties, new DirectRoute(properties.address(), sessions, new FyersAnswers()), prices, catalog, clock);
	}

	FyersBroker(FyersProperties properties, BrokerRoute route, BrokerPrices prices, InstrumentCatalog catalog,
			Clock clock) {
		BrokerCalls calls = new BrokerCalls(route, new FyersAnswers());
		FyersSymbols symbols = new FyersSymbols(catalog, clock);
		this.properties = properties;
		this.orders = new FyersOrders(calls, symbols);
		this.broker = Broker.builder(FyersProfile.PROFILE)
				.orders(orders)
				.rules(new FyersRules(Product.valueOf(properties.product())))
				.account(new FyersAccount(calls, symbols, clock))
				.prices(prices)
				.gtt(new FyersGtt(calls, symbols, orders))
				.conversion(new FyersConversion(calls, symbols))
				.build();
	}

	/** Fyers as the rest of the service sees it. */
	public Broker broker() {
		return broker;
	}

	/** News of its orders, from Fyers's WebSocket and its order book. */
	public BrokerOrderUpdates updates(BrokerSessions sessions, BrokerOrderUpdates.Wiring wiring) {
		return new BrokerOrderUpdates(CODE, orders::orderBook, new FyersOrderSocket(properties.stream().url()), sessions,
				properties.stream().pollEvery(), wiring);
	}
}
