package com.algotrade.broker_service.model;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

@Builder
@Jacksonized
public record GttOrderRequest(

		@NotBlank(message = "GTT type is required")
		String type,                  // SINGLE (1 trigger, 1 leg) or TWO_LEG (2 triggers, 2 legs)

		@NotBlank(message = "Symbol is required")
		String symbol,                // e.g., "RELIANCE"

		@NotBlank(message = "Exchange is required")
		String exchange,              // Canonical: "NSE", "MCX"

		Double lastPrice,             // Current LTP. Null when broker does not require it

		@NotEmpty(message = "Trigger values cannot be empty")
		List<Double> triggerValues,   // 1 value for SINGLE, 2 for TWO_LEG. Service layer enforces count.

		@NotEmpty(message = "Order legs cannot be empty")
		@Valid
		List<GttLeg> orders,          // 1 leg for SINGLE, 2 for TWO_LEG. Service layer enforces count.

		@Size(max = 20, message = "Tag must not exceed 20 characters")
		@Pattern(regexp = "^[a-zA-Z0-9]*$", message = "Tag must be alphanumeric")
		String tag                    // Optional caller tracking reference

		) {

	@Builder
	@Jacksonized
	public record GttLeg(

			@NotBlank(message = "Transaction type is required")
			String transactionType,   // BUY or SELL

			@NotBlank(message = "Product is required")
			String product,           // Canonical: CNC, MIS, NRML

			@NotBlank(message = "Order type is required")
			String orderType,         // Canonical: LIMIT, MARKET

			@Min(value = 1, message = "Quantity must be at least 1")
			int quantity,             // Quantity to place upon trigger

			Double price              // Limit price of the placed order. Null for MARKET orders

			) {}
}