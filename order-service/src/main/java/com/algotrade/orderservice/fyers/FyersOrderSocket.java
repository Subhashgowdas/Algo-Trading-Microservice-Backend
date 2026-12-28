package com.algotrade.orderservice.fyers;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.updates.OrderSocket;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Fyers's general WebSocket as an order stream (fyers.in/api-docs/v3, General Socket): nothing comes until
 * orders are asked for, then {@code {"s":"ok","orders":{...}}} for each change of an order. The text
 * {@code ping} is sent every 10 s and answered {@code pong}.
 */
final class FyersOrderSocket implements OrderSocket {

	private static final String PONG = "pong";

	private final URI url;

	FyersOrderSocket(URI url) {
		this.url = url;
	}

	@Override
	public Address address(BrokerSession session) {
		return new Address(url, Map.of("Authorization", session.authorization(FyersProperties.AUTHORIZATION)));
	}

	@Override
	public String hello() {
		return "{\"T\":\"SUB_ORD\",\"SLIST\":[\"orders\"],\"SUB_T\":1}";
	}

	@Override
	public String ping() {
		return "ping";
	}

	/** Three pings unanswered, and time for the last. */
	@Override
	public Duration silentFor() {
		return Duration.ofSeconds(40);
	}

	@Override
	public List<BrokerOrderReport> read(String message) {
		if (PONG.equals(message.strip())) {
			return List.of();
		}
		JsonNode root = BrokerJson.object(message);
		if (root == null) {
			throw new IllegalArgumentException("not JSON");
		}
		JsonNode orders = root.path("orders");
		List<BrokerOrderReport> reports = new ArrayList<>();
		if (orders.isObject()) {
			reports.add(FyersOrders.report(orders));
		} else if (orders.isArray()) {
			orders.forEach(order -> reports.add(FyersOrders.report(order)));
		}
		return reports;
	}
}
