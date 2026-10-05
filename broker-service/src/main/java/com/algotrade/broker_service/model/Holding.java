package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical delivery holding.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Long/Double/Integer/Boolean) so Jackson can omit them when null.
 *
 * A holding represents a settled or unsettled position in the Demat
 * account. P&L and price fields are authoritative from the broker — do
 * not recompute locally.
 *
 * Field availability varies widely by broker. Zerodha returns a detailed
 * quantity breakdown (used, t1, collateral, authorised) and a discrepancy
 * flag. Upstox adds companyName, haircut, and collateral_type.
 * Unavailable fields are null.
 * 
 * Adapters must normalize broker-specific math to populate availableQuantity.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record Holding(

		String symbol,                    // Trading symbol (e.g., "RELIANCE")

		String exchange,                  // Canonical exchange (NSE, BSE)

		String instrumentToken,           // Broker's internal instrument ID. Null if not returned

		String isin,                      // ISIN for equities. Null if not returned

		String companyName,               // Full company name. Null if not returned

		String product,                   // Canonical product (usually CNC). Null if not returned

		// ─── Quantity Breakdown ─────────────────────────────────────
		int totalQuantity,                // Aggregate quantity held across Demat and pool

		Integer availableQuantity,        // Normalized sellable quantity. MUST be computed by adapter if broker omits it.

		Integer t1Quantity,               // Unsettled (T+1) quantity pending clearing. Null if not returned

		Integer dpQuantity,               // Fully settled quantity held in Demat. Null if not returned

		Integer usedQuantity,             // Quantity locked in active open orders. Null if not returned

		Integer collateralQuantity,       // Quantity pledged for trading margin. Null if not returned

		Integer authorisedQuantity,       // Quantity pre-authorised for selling via CDSL eDIS. Null if not returned

		Integer soldQuantity,             // Cumulative quantity sold from this holding today. Null if not returned

		// ─── Pricing ────────────────────────────────────────────────
		double averagePrice,              // Weighted average purchase price

		double lastPrice,                 // Last traded market price

		Double closePrice,                // Previous session close price. Null if not returned

		// ─── P&L ────────────────────────────────────────────────────
		double profitAndLoss,             // Total absolute P&L on the holding

		Double pnlPercentage,             // Total P&L percentage. Null if not returned

		Double dayChange,                 // Absolute price change today. Null if not returned

		Double dayChangePercentage,       // Percentage price change today. Null if not returned

		// ─── Collateral & Compliance ────────────────────────────────
		String collateralType,            // Type of pledge (e.g., "WC", "FD"). Null if not returned

		Double haircut,                   // Haircut percentage applied to pledged collateral. Null if not returned

		Boolean discrepancy               // True if buy average is unverified. Null if broker does not expose

		) {}