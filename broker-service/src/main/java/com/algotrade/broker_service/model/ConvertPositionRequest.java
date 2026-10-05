package com.algotrade.broker_service.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Request payload to convert a position's product type
 * (e.g., MIS → CNC, or MIS → NRML).
 *
 * Rule: Required fields use primitives. Optional fields use boxed types.
 *
 * Adapters map canonical product names to broker-specific strings. Zerodha
 * requires 'position_type' to distinguish intraday (day) from carryforward
 * (overnight) legs — a single symbol+product combination can have both.
 *
 * Bean Validation applies at the controller boundary.
 */
@Builder
@Jacksonized
public record ConvertPositionRequest(

		@NotBlank(message = "Symbol is required")
		String symbol,                // Trading symbol

		@NotBlank(message = "Exchange is required")
		String exchange,              // Canonical exchange code (NSE, BSE, NFO, MCX)

		@NotBlank(message = "Transaction type is required")
		String transactionType,       // BUY or SELL

		@NotBlank(message = "Position type is required")
		String positionType,          // DAY or OVERNIGHT (canonical); adapter maps to broker string

		@Min(value = 1, message = "Quantity must be at least 1")
		int quantity,                 // Quantity to convert

		@NotBlank(message = "Current product is required")
		String oldProduct,            // Canonical product (MIS, NRML, CNC)

		@NotBlank(message = "Target product is required")
		String newProduct             // Canonical product (CNC, NRML)

		) {}