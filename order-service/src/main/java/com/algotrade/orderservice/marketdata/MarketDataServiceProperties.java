package com.algotrade.orderservice.marketdata;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.web.client.RestClient;

import com.algotrade.security.internal.InternalClients;

/**
 * Where live prices come from, {@code app.market-data.*}: market-data-service's internal API (its
 * ticker, so polling here never spends the broker's quote limit). There is no other source: with no
 * url, live prices are UNAVAILABLE.
 *
 * @param url            market-data-service, e.g. http://localhost:8084; empty: off
 * @param internalApiKey the service key market-data-service expects (INTERNAL_API_KEY, the same value there)
 * @param timeout        per call; one that does not answer in time is UNAVAILABLE
 */
@ConfigurationProperties("app.market-data")
public record MarketDataServiceProperties(URI url, String internalApiKey, @DefaultValue("2s") Duration timeout) {

	public boolean enabled() {
		return url != null && !url.toString().isBlank();
	}

	/** @throws IllegalStateException without the service key */
	RestClient client(String usedFor) {
		return InternalClients.create(url, internalApiKey, timeout, usedFor + " from market-data-service");
	}
}
