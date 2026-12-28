package com.algotrade.orderservice.zerodha;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.BrokerRoute;
import com.algotrade.orderservice.broker.http.DirectRoute;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.updates.BrokerOrderUpdates;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Zerodha through Kite Connect v3, put together: {@link ZerodhaOrders}, {@link ZerodhaRules},
 * {@link ZerodhaAccount}, {@link ZerodhaGtt} and {@link ZerodhaConversion} over one {@link BrokerRoute},
 * with prices from market-data-service. Nothing outside this package sees Kite.
 */
public final class ZerodhaBroker {

	public static final String CODE = "ZERODHA";

	private final ZerodhaOrders orders;
	private final Broker broker;

	/** Straight to Kite with the user's session. */
	public ZerodhaBroker(ZerodhaProperties properties, BrokerSessions sessions, BrokerPrices prices, Clock clock) {
		this(properties, new DirectRoute(properties.address(), sessions, new KiteAnswers()), prices, clock);
	}

	ZerodhaBroker(ZerodhaProperties properties, BrokerRoute route, BrokerPrices prices, Clock clock) {
		BrokerCalls calls = new BrokerCalls(route, new KiteAnswers());
		this.orders = new ZerodhaOrders(calls, properties.marketProtection());
		this.broker = Broker.builder(ZerodhaProfile.PROFILE)
				.orders(orders)
				.rules(new ZerodhaRules(Product.valueOf(properties.product())))
				.account(new ZerodhaAccount(calls, clock))
				.prices(prices)
				.gtt(new ZerodhaGtt(calls))
				.conversion(new ZerodhaConversion(calls))
				.build();
	}

	/** Zerodha as the rest of the service sees it. */
	public Broker broker() {
		return broker;
	}

	ZerodhaOrders orders() {
		return orders;
	}

	/** News of its orders, from Kite's WebSocket at {@code stream} and its order book. */
	public BrokerOrderUpdates updates(URI stream, Duration pollEvery, BrokerSessions sessions,
			BrokerOrderUpdates.Wiring wiring) {
		return new BrokerOrderUpdates(CODE, orders::orderBook, new KiteOrderSocket(stream), sessions, pollEvery, wiring);
	}
}
