package com.algotrade.broker_service.admin;

import com.algotrade.broker_service.entity.BrokerMetadata;
import com.algotrade.broker_service.entity.EntityStatus;

import tools.jackson.databind.JsonNode;

/**
 * Everything an admin edits for one broker: the whole {@code broker_metadata} row except the
 * bookkeeping columns. Also the shape of a history snapshot.
 */
public record BrokerMetadataDocument(String brokerCode, String displayName, String baseUrl, String authUrl,
		EntityStatus status, JsonNode endpoints, JsonNode capabilities, JsonNode dictionary, JsonNode fieldRules,
		JsonNode rateLimits, JsonNode credentialFields) {

	public static BrokerMetadataDocument of(BrokerMetadata m) {
		return new BrokerMetadataDocument(m.getBrokerCode(), m.getDisplayName(), m.getBaseUrl(), m.getAuthUrl(),
				m.getStatus(), m.getEndpoints(), m.getCapabilities(), m.getDictionary(), m.getFieldRules(),
				m.getRateLimits(), m.getCredentialFields());
	}

	/** Copies the document onto the row (the code never changes). */
	void applyTo(BrokerMetadata m) {
		m.setDisplayName(displayName.trim());
		m.setBaseUrl(baseUrl.trim());
		m.setAuthUrl(authUrl.trim());
		m.setStatus(status);
		m.setEndpoints(endpoints);
		m.setCapabilities(capabilities);
		m.setDictionary(dictionary);
		m.setFieldRules(fieldRules);
		m.setRateLimits(rateLimits);
		m.setCredentialFields(credentialFields);
	}
}
