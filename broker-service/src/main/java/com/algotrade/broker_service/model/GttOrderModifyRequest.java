package com.algotrade.broker_service.model;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical request to modify an existing GTT order.
 *
 * Modification replaces the entire GTT body — there is no patch semantics.
 * Bean Validation applies at the controller boundary.
 */
@Builder
@Jacksonized
public record GttOrderModifyRequest(

		@NotBlank(message = "GTT ID is required for modification")
		String gttId,                     // Broker-assigned GTT trigger ID

		@NotNull(message = "GTT request body is required for modification")
		@Valid
		GttOrderRequest request           // Full replacement payload

		) {}