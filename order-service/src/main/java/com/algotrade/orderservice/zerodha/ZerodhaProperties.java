package com.algotrade.orderservice.zerodha;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import com.algotrade.orderservice.broker.http.BrokerRoute;
import com.algotrade.orderservice.broker.http.DirectRoute;

/**
 * Settings for the Zerodha (Kite Connect v3) adapter, {@code app.brokers.zerodha.*}.
 *
 * @param enabled          turns the adapter on; its sessions come from broker-service, its calls go out by a {@link BrokerRoute}
 * @param baseUrl          the Kite API; a simulated Kite in tests
 * @param product          the product of an equity plan that names none: CNC (delivery, no auto
 *                         square-off) or MTF. Derivative plans default to NRML. A plan may choose its
 *                         own product. Intraday (MIS) plans are closed by AlgoTrade before Zerodha's
 *                         square-off (see {@code IntradayProperties})
 * @param marketProtection sent with MARKET and SL-M orders, which Kite refuses without it over the
 *                         API: -1 lets Zerodha choose the protection band, 0 &lt; n &lt;= 100 is a percentage
 * @param connectTimeout   time to connect to Kite
 * @param readTimeout      time to wait for Kite's answer; must stay well below 30 s, the time after
 *                         which an unanswered order is looked up for the last time
 */
@ConfigurationProperties("app.brokers.zerodha")
public record ZerodhaProperties(
		@DefaultValue("false") boolean enabled,
		@DefaultValue("https://api.kite.trade") URI baseUrl,
		@DefaultValue("CNC") String product,
		@DefaultValue("-1") String marketProtection,
		@DefaultValue("3s") Duration connectTimeout,
		@DefaultValue("7s") Duration readTimeout) {

	public ZerodhaProperties {
		if (readTimeout.compareTo(Duration.ofSeconds(20)) > 0) {
			throw new IllegalArgumentException("app.brokers.zerodha.read-timeout must be at most 20s");
		}
		if (!product.matches("CNC|MTF")) {
			throw new IllegalArgumentException("app.brokers.zerodha.product must be CNC or MTF (the default for equity plans)");
		}
		if (!marketProtection.matches("-1|[1-9][0-9]?(\\.[0-9]+)?|100")) {
			throw new IllegalArgumentException("app.brokers.zerodha.market-protection must be -1 or 1-100");
		}
	}

	/** Kite, and how it wants to be called. */
	DirectRoute.Address address() {
		return new DirectRoute.Address(baseUrl, "token {apiKey}:{accessToken}", Map.of("X-Kite-Version", "3"), connectTimeout,
				readTimeout);
	}
}
