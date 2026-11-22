package com.algotrade.broker_service.model;

import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical request to cancel an existing GTT order.
 * Bean Validation applies at the controller boundary.
 */
@Builder
@Jacksonized
public record GttCancelRequest(

		@NotBlank(message = "GTT ID is required for cancellation")
		String gttId                      // Broker-assigned GTT trigger ID

		) {}