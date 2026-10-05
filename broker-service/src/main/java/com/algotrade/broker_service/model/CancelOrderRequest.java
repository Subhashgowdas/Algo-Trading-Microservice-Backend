package com.algotrade.broker_service.model;

import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

@Builder
@Jacksonized
public record CancelOrderRequest(

		@NotBlank(message = "Order ID is required for cancellation")
		String orderId,               // The unique broker order ID to cancel

		@NotBlank(message = "Variety is required for routing")
		String variety,               // Canonical variety of the original order (e.g., REGULAR, CO)

		String parentOrderId          // Optional: Required when cancelling child legs of CO/BO. Null if standalone

		) {}