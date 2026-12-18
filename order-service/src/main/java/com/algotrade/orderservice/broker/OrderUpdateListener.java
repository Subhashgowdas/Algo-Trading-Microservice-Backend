package com.algotrade.orderservice.broker;

/** Where adapters push order updates (Kite: the WebSocket order stream; paper: its fills). */
public interface OrderUpdateListener {

	void onUpdate(String brokerCode, long userId, BrokerOrderReport report);
}
