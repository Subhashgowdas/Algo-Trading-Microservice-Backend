package com.algotrade.orderservice.broker.zerodha;

import java.net.URI;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where broker sessions come from: broker-service's internal API, {@code app.broker-service.*}.
 *
 * @param url            broker-service
 * @param internalApiKey the service key broker-service expects (INTERNAL_API_KEY, the same value in both)
 * @param timeout        per call; a session read that does not answer means nothing is sent
 * @param cacheFor       how long a session is reused before asking again
 */
@ConfigurationProperties("app.broker-service")
public record BrokerServiceProperties(
		@DefaultValue("http://localhost:8082") URI url,
		String internalApiKey,
		@DefaultValue("3s") Duration timeout,
		@DefaultValue("60s") Duration cacheFor) {

	public boolean hasKey() {
		return internalApiKey != null && internalApiKey.trim().length() >= 32;
	}
}
