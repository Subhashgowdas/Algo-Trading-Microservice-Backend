package com.algotrade.broker_service.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The one-time token the broker's login page redirects back with. */
public record BrokerSessionRequest(
		@NotBlank(message = "requestToken is required")
		@Size(max = 512, message = "requestToken is too long")
		String requestToken) {
}
