package com.algotrade.broker_service.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.algotrade.broker_service.admin.AdminDtos.Problem;
import com.algotrade.broker_service.entity.EntityStatus;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class BrokerMetadataValidatorTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Test
	void aCompleteDocumentPasses() {
		assertThat(BrokerMetadataValidator.validate(document("""
				{"orders": {"place": {"method": "POST", "path": "/orders/{variety}"}}}""",
				"""
				[{"name": "apiKey", "label": "API key", "secret": false, "required": true, "maxLength": 64}]"""))).isEmpty();
	}

	@Test
	void problemsComeWithTheirPath() {
		var problems = BrokerMetadataValidator.validate(document("""
				{"orders": {"place": {"method": "FETCH", "path": "orders"}}}""",
				"""
				[{"name": "apiKey", "label": "API key"}, {"name": "apiKey", "label": "", "maxLength": 0}]"""));

		assertThat(problems).extracting(Problem::path).containsExactlyInAnyOrder(
				"endpoints.orders.place.path",
				"endpoints.orders.place.method",
				"credentialFields[1].name",
				"credentialFields[1].label",
				"credentialFields[1].maxLength");
	}

	@Test
	void plainHttpIsOnlyAllowedForLocalhost() {
		var doc = new BrokerMetadataDocument("TESTBROKER", "Test", "http://api.example.com", "http://localhost:9000",
				EntityStatus.ACTIVE, node("{}"), node("{}"), node("{}"), node("{}"), node("{}"),
				node("[{\"name\":\"apiKey\",\"label\":\"API key\"}]"));

		assertThat(BrokerMetadataValidator.validate(doc)).extracting(Problem::path).containsExactly("baseUrl");
	}

	private static BrokerMetadataDocument document(String endpoints, String credentialFields) {
		return new BrokerMetadataDocument("TESTBROKER", "Test Broker", "https://api.example.com",
				"https://login.example.com", EntityStatus.ACTIVE, node(endpoints), node("{}"), node("{}"), node("{}"),
				node("{}"), node(credentialFields));
	}

	private static JsonNode node(String json) {
		return JSON.readTree(json);
	}
}
