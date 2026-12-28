package com.algotrade.brokerservice.broker;

import java.util.Locale;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * What a broker's login needs from its published metadata ({@code broker_metadata}): the API address
 * and the login page. Older copies in Redis also carry the order sections that were removed; they are
 * ignored.
 *
 * @param baseUrl the broker's API, e.g. https://api.kite.trade
 * @param authUrl the broker's login page
 * @param version the published version (broker_metadata.version); lets every instance tell whether its copy is current
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BrokerLoginConfig(String brokerCode, String baseUrl, String authUrl, long version) {

	public BrokerLoginConfig {
		if (brokerCode == null || brokerCode.isBlank()) {
			throw new IllegalArgumentException("brokerCode must not be null or blank");
		}
		brokerCode = brokerCode.trim().toUpperCase(Locale.ROOT);
		baseUrl = withoutTrailingSlash(Objects.requireNonNull(baseUrl, "baseUrl must not be null"));
		authUrl = withoutTrailingSlash(Objects.requireNonNull(authUrl, "authUrl must not be null"));
	}

	private static String withoutTrailingSlash(String url) {
		String trimmed = url.trim();
		return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
	}
}
