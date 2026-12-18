package com.algotrade.broker_service.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The internal API (other AlgoTrade services, never browsers), {@code app.internal.*}.
 *
 * @param apiKey shared with the calling services (INTERNAL_API_KEY); at least 32 characters, else
 *               the internal API is off and answers 404
 */
@ConfigurationProperties("app.internal")
public record InternalApiProperties(String apiKey) {

	static final int MIN_KEY_LENGTH = 32;

	public boolean enabled() {
		return apiKey != null && apiKey.trim().length() >= MIN_KEY_LENGTH;
	}
}
