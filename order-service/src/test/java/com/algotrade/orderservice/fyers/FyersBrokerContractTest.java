package com.algotrade.orderservice.fyers;

import java.time.Clock;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerContract;

/** Fyers keeps the broker contract, against a simulated Fyers with an empty order book. */
class FyersBrokerContractTest extends BrokerContract {

	static FyersApi api;

	@BeforeAll
	static void start() {
		api = new FyersApi();
	}

	@AfterAll
	static void stop() {
		api.server.stop();
	}

	@BeforeEach
	void reset() {
		api.reset();
	}

	@Override
	protected Broker broker() {
		return api.broker(Clock.systemUTC());
	}
}
