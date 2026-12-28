package com.algotrade.orderservice.zerodha;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.http.BrokerJson;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.updates.OrderSocket;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Kite's WebSocket as an order stream. Kite sends order updates as text
 * {@code {"type":"order","data":{...}}} (the same order shape as the order book), errors as
 * {@code {"type":"error","data":"..."}}, and a one-byte binary heartbeat about every second. Market
 * ticks are binary too, but nothing is subscribed, so none come.
 */
final class KiteOrderSocket implements OrderSocket {

	private static final Logger log = LoggerFactory.getLogger(KiteOrderSocket.class);

	private final URI url;

	KiteOrderSocket(URI url) {
		this.url = url;
	}

	/** wss://ws.kite.trade?api_key=…&amp;access_token=… */
	@Override
	public Address address(BrokerSession session) {
		String query = "api_key=" + URLEncoder.encode(session.apiKey(), StandardCharsets.UTF_8) + "&access_token="
				+ URLEncoder.encode(session.accessToken(), StandardCharsets.UTF_8);
		String base = url.toString();
		return new Address(URI.create(base + (base.contains("?") ? "&" : "?") + query), Map.of());
	}

	@Override
	public Duration silentFor() {
		return Duration.ofSeconds(60);
	}

	@Override
	public List<BrokerOrderReport> read(String message) {
		JsonNode root = BrokerJson.object(message);
		if (root == null) {
			throw new IllegalArgumentException("not JSON");
		}
		String type = BrokerJson.text(root.path("type"));
		if ("order".equals(type) && root.path("data").isObject()) {
			return List.of(ZerodhaOrders.report(root.path("data")));
		}
		if ("error".equals(type)) {
			log.warn("Kite stream reports: {}", BrokerJson.text(root.path("data")));
		}
		return List.of();
	}
}
