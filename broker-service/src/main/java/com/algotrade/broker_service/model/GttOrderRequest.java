package com.algotrade.broker_service.model;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical Good-Till-Triggered (GTT) order placement request.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Double/Integer) so Jackson can omit them when null.
 *
 * A GTT is composed of one or more GttLeg records. Each leg contains BOTH
 * the trigger condition and the order action, keeping them paired.
 *
 * Type semantics: SINGLE requires exactly 1 leg; OCO requires exactly 2.
 * Count validation is performed by the service layer's GttOrderValidator,
 * not by Bean Validation on this record.
 *
 * Adapter translation reference:
 *   - Zerodha:   condition.trigger_values[i] ← legs[i].triggerPrice
 *                orders[i]                     ← legs[i] order fields
 *   - Upstox:    rules[i].strategy            ← legs[i].strategy
 *                rules[i].trigger_type        ← legs[i].triggerType
 *                rules[i].trigger_price       ← legs[i].triggerPrice
 *                orders[i].leg_name           ← legs[i].legName
 *   - Dhan:      price, triggerPrice, price1, triggerPrice1, quantity1
 *                flattened from legs[]
 *   - Fyers:     leg1/leg2 nested structure with per-leg fields
 *   - Angel One: flat fields with stoplossprice + stoplosstriggerprice
 *
 * Bean Validation applies at the controller boundary.
 */
@Builder
@Jacksonized
public record GttOrderRequest(

		// ─── Identification ─────────────────────────────────────────
		@NotBlank(message = "GTT type is required")
		String type,                      // Canonical: SINGLE or OCO

		@NotBlank(message = "Symbol is required")
		String symbol,                    // Trading symbol (e.g., "RELIANCE")

		@NotBlank(message = "Exchange is required")
		String exchange,                  // Canonical exchange (NSE, BSE, NFO, MCX)

		Double lastPrice,                 // Reference LTP. Null if broker does not require it

		@NotEmpty(message = "At least one order leg must be provided")
		@Valid
		List<GttLeg> legs,                // 1 leg for SINGLE, 2 legs for OCO

		// ─── Metadata ───────────────────────────────────────────────
		@Size(max = 20, message = "Tag must not exceed 20 characters")
		@Pattern(regexp = "^[a-zA-Z0-9]*$", message = "Tag must be alphanumeric")
		String tag                        // Optional caller reference

		) {}