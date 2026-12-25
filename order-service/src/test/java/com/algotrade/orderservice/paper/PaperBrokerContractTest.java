package com.algotrade.orderservice.paper;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.BrokerContract;
import com.algotrade.orderservice.trading.TradingHarness;

/** Paper keeps the broker contract, on its own book and typed prices. */
class PaperBrokerContractTest extends BrokerContract {

	final TradingHarness h = new TradingHarness();

	@Override
	protected Broker broker() {
		return h.registry.find(PaperExchange.CODE).orElseThrow();
	}
}
