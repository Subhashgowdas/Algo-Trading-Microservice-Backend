package com.algotrade.brokerservice.admin;

import com.algotrade.brokerservice.entity.BrokerMetadata;
import com.algotrade.brokerservice.entity.EntityStatus;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import tools.jackson.databind.JsonNode;

/**
 * Everything an admin edits for one broker: its login (API address, login page, credential form),
 * its name and status. Also the shape of a history snapshot.
 * <p>
 * Order calls moved to order-service, so the old order sections (endpoints, capabilities, dictionary,
 * fieldRules, rateLimits) are gone. A document that still has them, from the admin screen or an old
 * snapshot, is read without them.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BrokerMetadataDocument(String brokerCode, String displayName, String baseUrl, String authUrl,
		EntityStatus status, JsonNode credentialFields) {

	public static BrokerMetadataDocument of(BrokerMetadata m) {
		return new BrokerMetadataDocument(m.getBrokerCode(), m.getDisplayName(), m.getBaseUrl(), m.getAuthUrl(),
				m.getStatus(), m.getCredentialFields());
	}

	/** Copies the document onto the row (the code never changes). */
	void applyTo(BrokerMetadata m) {
		m.setDisplayName(displayName.trim());
		m.setBaseUrl(baseUrl.trim());
		m.setAuthUrl(authUrl.trim());
		m.setStatus(status);
		m.setCredentialFields(credentialFields);
	}
}
