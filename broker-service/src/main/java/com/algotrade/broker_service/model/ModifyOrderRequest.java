package com.algotrade.broker_service.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

@Builder
@Jacksonized
public record ModifyOrderRequest(

		@NotBlank(message = "Order ID is required for modification")
		String orderId,               // The unique broker order ID to modify

		@NotBlank(message = "Variety is required for routing")
		String variety,               // Canonical variety of the original order (e.g., REGULAR)

		@Min(value = 1, message = "Modified quantity must be at least 1")
		Integer quantity,             // New total quantity. Must be >= filled quantity. Null if unchanged

		Double price,                 // New limit price. Null if unchanged

		Double triggerPrice,          // New trigger price for SL/SL_M. Null if unchanged

		String orderType,             // New canonical order type (e.g., LIMIT to MARKET). Null if unchanged

		String validity,              // New canonical validity (e.g., DAY to IOC). Null if unchanged

		@Min(value = 1, message = "Disclosed quantity must be at least 1")
		Integer discloseQuantity      // New disclosed quantity. Null if unchanged

		) {}