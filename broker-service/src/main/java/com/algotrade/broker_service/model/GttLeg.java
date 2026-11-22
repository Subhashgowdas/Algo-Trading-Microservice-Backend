package com.algotrade.broker_service.model;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical GTT leg — a single Condition + Action pair.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Double) so Jackson can omit them when null.
 *
 * triggerType and strategy are optional. When null, the adapter infers:
 *   - strategy   : STOPLOSS if triggerPrice is below lastPrice, TARGET otherwise
 *   - triggerType: BELOW if strategy is STOPLOSS, ABOVE if TARGET
 *
 * legName is optional and used by brokers with explicit leg identification
 * (Upstox: STOPLOSS/TARGET, Dhan: TARGET_LEG/STOP_LOSS_LEG). Adapters for
 * brokers with positional leg matching (Zerodha) leave it null.
 */
@Builder
@Jacksonized
public record GttLeg(

		// ─── Trigger Condition ──────────────────────────────────────
		@Positive(message = "Trigger price must be positive")
		double triggerPrice,          // Price at which this leg activates

		String triggerType,           // Canonical: ABOVE, BELOW, IMMEDIATE. Null if adapter infers

		String strategy,              // Canonical: ENTRY, TARGET, STOPLOSS. Null if adapter infers

		String legName,               // Broker-specific leg identifier. Null if not needed

		// ─── Order Action ───────────────────────────────────────────
		@NotBlank(message = "Transaction type is required")
		String transactionType,       // Canonical: BUY or SELL

		@NotBlank(message = "Product is required")
		String product,               // Canonical product (CNC, MIS, NRML)

		@NotBlank(message = "Order type is required")
		String orderType,             // Canonical order type (LIMIT, MARKET)

		@Min(value = 1, message = "Quantity must be at least 1")
		int quantity,                 // Quantity to place on trigger

		Double price                  // Limit price. Null for MARKET

		) {}