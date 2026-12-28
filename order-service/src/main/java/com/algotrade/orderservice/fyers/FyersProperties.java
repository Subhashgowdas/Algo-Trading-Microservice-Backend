package com.algotrade.orderservice.fyers;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import com.algotrade.orderservice.broker.http.DirectRoute;

/**
 * Settings for the Fyers (API v3) adapter, {@code app.brokers.fyers.*}.
 *
 * @param enabled        turns the adapter on; its sessions come from broker-service
 * @param baseUrl        the Fyers API; a simulated one in tests
 * @param product        the product of an equity plan that names none: CNC or MTF. Derivative plans default to NRML
 * @param connectTimeout time to connect to Fyers
 * @param readTimeout    time to wait for Fyers's answer; must stay well below 30 s, the time after which an
 *                       unanswered order is looked up for the last time
 * @param stream         its order updates
 */
@ConfigurationProperties("app.brokers.fyers")
public record FyersProperties(
		@DefaultValue("false") boolean enabled,
		@DefaultValue("https://api-t1.fyers.in/api/v3") URI baseUrl,
		@DefaultValue("CNC") String product,
		@DefaultValue("3s") Duration connectTimeout,
		@DefaultValue("7s") Duration readTimeout,
		@DefaultValue Stream stream) {

	/** Fyers's Authorization header, on every call and on the socket. */
	static final String AUTHORIZATION = "{apiKey}:{accessToken}";

	/**
	 * @param url       Fyers's general WebSocket
	 * @param pollEvery the order book is read at least this often while orders are live, and always right after a
	 *                  (re)connect
	 */
	public record Stream(
			@DefaultValue("wss://socket.fyers.in/trade/v3") URI url,
			@DefaultValue("30s") Duration pollEvery) {}

	public FyersProperties {
		if (readTimeout.compareTo(Duration.ofSeconds(20)) > 0) {
			throw new IllegalArgumentException("app.brokers.fyers.read-timeout must be at most 20s");
		}
		if (!product.matches("CNC|MTF")) {
			throw new IllegalArgumentException("app.brokers.fyers.product must be CNC or MTF (the default for equity plans)");
		}
	}

	/** Fyers, and how it wants to be called. */
	DirectRoute.Address address() {
		return new DirectRoute.Address(baseUrl, AUTHORIZATION, Map.of(), connectTimeout, readTimeout);
	}
}
