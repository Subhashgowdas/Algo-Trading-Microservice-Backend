package com.algotrade.broker_service.dto;

import java.util.Map;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/**
 * New credentials for one broker, keyed by the field names in that broker's
 * {@link CredentialField credential form}. Replaces any stored credentials.
 */
public record SaveCredentialsRequest(
		@NotEmpty(message = "fields are required")
		@Size(max = 20, message = "too many fields")
		Map<String, String> fields) {
}
