package com.algotrade.orderservice.broker.port;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;

/** Where brokers push order updates (Zerodha: the WebSocket order stream; paper: its fills). */
public interface OrderUpdates {

	void onUpdate(String brokerCode, long userId, BrokerOrderReport report);
}
