package com.algotrade.brokerservice.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.algotrade.brokerservice.admin.AdminDtos.Problem;
import com.algotrade.brokerservice.entity.EntityStatus;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BrokerMetadataValidatorTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void aCompleteDocumentPasses() {
		assertThat(BrokerMetadataValidator.validate(document("""
				[{"name": "apiKey", "label": "API key", "secret": false, "required": true, "maxLength": 64}]"""))).isEmpty();
	}

	@Test
	void problemsComeWithTheirPath() {
		var problems = BrokerMetadataValidator.validate(document("""
				[{"name": "apiKey", "label": "API key"}, {"name": "apiKey", "label": "", "maxLength": 0}]"""));

		assertThat(problems).extracting(Problem::path).containsExactlyInAnyOrder(
				"credentialFields[1].name",
				"credentialFields[1].label",
				"credentialFields[1].maxLength");
	}

	@Test
	void plainHttpIsOnlyAllowedForLocalhost() {
		var doc = new BrokerMetadataDocument("TESTBROKER", "Test", "http://api.example.com", "http://localhost:9000",
				EntityStatus.ACTIVE, node("[{\"name\":\"apiKey\",\"label\":\"API key\"}]"));

		assertThat(BrokerMetadataValidator.validate(doc)).extracting(Problem::path).containsExactly("baseUrl");
	}

	/** The admin screen still sends the old order sections, and old history snapshots have them. */
	@Test
	void theOldOrderSectionsAreReadWithoutThem() {
		BrokerMetadataDocument doc = JSON.readValue("""
				{"brokerCode": "TESTBROKER", "displayName": "Test Broker", "baseUrl": "https://api.example.com",
				 "authUrl": "https://login.example.com", "status": "ACTIVE",
				 "endpoints": {"orders": {"place": {"method": "POST", "path": "/orders/{variety}"}}},
				 "capabilities": {}, "dictionary": {}, "fieldRules": {}, "rateLimits": {"ordersPerSecond": 10},
				 "credentialFields": [{"name": "apiKey", "label": "API key"}]}""", BrokerMetadataDocument.class);

		assertThat(doc.baseUrl()).isEqualTo("https://api.example.com");
		assertThat(BrokerMetadataValidator.validate(doc)).isEmpty();
		assertThat(JSON.valueToTree(doc).has("endpoints")).isFalse();
	}

	private static BrokerMetadataDocument document(String credentialFields) {
		return new BrokerMetadataDocument("TESTBROKER", "Test Broker", "https://api.example.com",
				"https://login.example.com", EntityStatus.ACTIVE, node(credentialFields));
	}

	private static JsonNode node(String json) {
		return JSON.readTree(json);
	}
}
