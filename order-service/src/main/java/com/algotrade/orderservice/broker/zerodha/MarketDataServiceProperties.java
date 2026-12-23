package com.algotrade.orderservice.broker.zerodha;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where Zerodha prices come from, {@code app.market-data.*}: market-data-service's internal API (its Kite
 * ticker, so polling here never spends Kite's one-quote-a-second). No url: order-service asks Kite itself.
 *
 * @param url     market-data-service, e.g. http://localhost:8084; empty: off
 * @param timeout per call; one that does not answer in time is asked of Kite directly
 */
@ConfigurationProperties("app.market-data")
public record MarketDataServiceProperties(URI url, @DefaultValue("2s") Duration timeout) {

	public boolean enabled() {
		return url != null && !url.toString().isBlank();
	}
}
