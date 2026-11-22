package com.algotrade.broker_service.dto;

import tools.jackson.databind.JsonNode;

public record BrokerMetaDataConfig(
	    String brokerCode,
	    String baseUrl,
	    String authUrl,
	    JsonNode endpoints,
	    JsonNode capabilities,
	    JsonNode dictionary,
	    JsonNode fieldRules,
	    JsonNode rateLimits
	) {}