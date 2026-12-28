package com.algotrade.brokerservice.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * What the broker's login page redirects back with: the one-time token (Kite's request token, Fyers' auth code, a
 * signed token of several hundred characters) and the login's state.
 */
public record BrokerSessionRequest(
		@NotBlank(message = "requestToken is required")
		@Size(max = 4096, message = "requestToken is too long")
		String requestToken,
		@NotBlank(message = "state is required")
		@Size(max = 128, message = "state is too long")
		String state) {
}
