package com.algotrade.broker_service.dto;

import com.fasterxml.jackson.databind.JsonNode;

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