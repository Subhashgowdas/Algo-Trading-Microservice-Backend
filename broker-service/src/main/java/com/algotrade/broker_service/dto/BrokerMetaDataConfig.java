package com.algotrade.broker_service.dto;

import java.util.Locale;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import tools.jackson.databind.JsonNode;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BrokerMetaDataConfig(
		String brokerCode,
		String baseUrl,
		String authUrl,
		JsonNode endpoints,
		JsonNode capabilities,
		JsonNode dictionary,
		JsonNode fieldRules,
		JsonNode rateLimits,
		/** The published version (broker_metadata.version); lets every instance tell whether its copy is current. */
		long version
) {

	public BrokerMetaDataConfig {
		if (brokerCode == null || brokerCode.isBlank()) {
			throw new IllegalArgumentException("brokerCode must not be null or blank");
		}
		brokerCode = brokerCode.trim().toUpperCase(Locale.ROOT);
		Objects.requireNonNull(baseUrl, "baseUrl must not be null");
		Objects.requireNonNull(authUrl, "authUrl must not be null");
		Objects.requireNonNull(endpoints, "endpoints must not be null");
		Objects.requireNonNull(capabilities, "capabilities must not be null");
		Objects.requireNonNull(dictionary, "dictionary must not be null");
		Objects.requireNonNull(fieldRules, "fieldRules must not be null");
		Objects.requireNonNull(rateLimits, "rateLimits must not be null");
	}
}