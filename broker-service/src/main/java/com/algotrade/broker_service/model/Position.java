package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical net position for a symbol.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Long/Double/Integer) so Jackson can omit them when null.
 *
 * A position represents the net exposure across all trades of the same
 * symbol+product+exchange combination. P&L and value fields are
 * authoritative from the broker — do not recompute locally.
 *
 * Field availability varies by broker. Zerodha returns buy/sell split,
 * day quantities, turnover values, and M2M P&L; Dhan and Fyers return
 * similar splits and values; Upstox returns a simplified view without
 * day splits. Unavailable fields are null.
 *
 * positionType is derived by the adapter from netQuantity: positive →
 * LONG, negative → SHORT, zero → CLOSED. If a broker provides its own
 * classification, the adapter uses that instead.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record Position(

		String symbol,                      // Trading symbol

		String exchange,                    // Canonical exchange (NSE, BSE, NFO, MCX, CDS)

		String instrumentToken,             // Broker's internal instrument ID. Null if not returned

		String product,                     // Canonical product (CNC, MIS, NRML, MTF)

		String positionType,                // LONG, SHORT, CLOSED — derived by adapter

		// ─── Quantity Tracking ──────────────────────────────────────
		int netQuantity,                    // Current open quantity (negative for short)

		int buyQuantity,                    // Total quantity bought

		int sellQuantity,                   // Total quantity sold

		Integer carryForwardQuantity,       // Quantity carried from previous sessions. Null if not returned

		Integer dayBuyQuantity,             // Quantity bought today. Null if not returned

		Integer daySellQuantity,            // Quantity sold today. Null if not returned

		// ─── Price & Value Tracking (Turnovers) ─────────────────────
		double averagePrice,                // Net average price of the open position (0.0 if closed)

		Double buyAveragePrice,             // Average price of all buy legs. Null if not returned

		Double sellAveragePrice,            // Average price of all sell legs. Null if not returned

		Double buyValue,                    // Total buy turnover/exposure. Null if not returned

		Double sellValue,                   // Total sell turnover/exposure. Null if not returned

		Double netValue,                    // Total net cash exposure. Null if not returned

		Double lastPrice,                   // Last traded price for live M2M. Null if not returned

		Double closePrice,                  // Previous session's close price. Null if not returned

		// ─── Profit and Loss ────────────────────────────────────────
		Double m2m,                         // Today's Mark-to-Market P&L against previous close. Null if not returned

		Double profitAndLoss,               // Total absolute P&L since inception (realised + unrealised). Null if not returned

		Double realizedProfitAndLoss,       // Booked P&L for closed quantities. Null if not returned

		Double unrealizedProfitAndLoss,     // Standing P&L for the currently open quantity. Null if not returned

		// ─── Derivatives ────────────────────────────────────────────
		Integer multiplier                  // Lot size multiplier. Null for equity (implicit 1)

		) {}