package com.algotrade.broker_service.model;

import java.util.List;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical real-time quote snapshot.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Long/Double/Integer) so Jackson can omit them when null.
 *
 * Snapshot semantics: values reflect the state at exchangeTimestamp.
 * Null fields mean "broker did not return this field".
 *
 * Field availability varies by broker. Zerodha returns comprehensive
 * quote data including depth and OI; Upstox V3 adds year_high, year_low,
 * and prev_oi; Dhan returns depth and circuit limits; Fyers returns
 * a simplified view with bid/ask but no full depth; Angel One returns
 * limited fields. Unavailable fields are null.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record Quote(

		String symbol,                // Trading symbol (e.g., "RELIANCE")

		String exchange,              // Canonical exchange (e.g., "NSE")

		String instrumentToken,       // Broker's internal instrument ID. Null if not returned

		// ─── Price & Volume ─────────────────────────────────────────
		double lastTradedPrice,       // Last traded price (always returned)

		Long lastTradedQuantity,      // Quantity of the last trade. Null if not returned

		Long volume,                  // Total traded volume today. Null if not returned

		Double averagePrice,          // VWAP / ATP for the day. Null if not returned

		// ─── Top of Book ────────────────────────────────────────────
		Double bid,                   // Best buy price. Null if not returned

		Double ask,                   // Best sell price. Null if not returned

		Integer bidQuantity,          // Pending quantity at best bid. Null if not returned

		Integer askQuantity,          // Pending quantity at best ask. Null if not returned

		Long totalBuyQuantity,        // Total buy quantity across entire order book. Null if not returned

		Long totalSellQuantity,       // Total sell quantity across entire order book. Null if not returned

		// ─── Market Depth ───────────────────────────────────────────
		List<QuoteDepthLevel> bids,   // Top bid levels (best first). Null if not returned

		List<QuoteDepthLevel> asks,   // Top ask levels (best first). Null if not returned

		// ─── OHLC ───────────────────────────────────────────────────
		Double open,                  // Session open price. Null if not returned

		Double high,                  // Session high. Null if not returned

		Double low,                   // Session low. Null if not returned

		Double close,                 // Previous session close. Null if not returned

		// ─── Changes & Limits ───────────────────────────────────────
		Double netChange,             // Absolute price change from previous close. Null if not returned

		Double changePercent,         // Percentage change from previous close. Null if not returned

		Double lowerCircuitLimit,     // Lower circuit boundary. Null if not applicable

		Double upperCircuitLimit,     // Upper circuit boundary. Null if not applicable

		// ─── Extended Range ─────────────────────────────────────────
		Double yearHigh,              // 52-week high. Null if not returned

		Double yearLow,               // 52-week low. Null if not returned

		// ─── Derivatives (Strictly Discrete Long values) ────────────
		Long openInterest,            // Outstanding OI (contracts/shares). Null for non-derivatives

		Long oiDayHigh,               // Highest OI for the day. Null if not returned

		Long oiDayLow,                // Lowest OI for the day. Null if not returned

		Long previousOi,              // OI from previous session. Null if not returned

		// ─── Timestamps ─────────────────────────────────────────────
		Long lastTradeTime,           // Epoch millis of the last trade. Null if not returned

		Long exchangeTimestamp        // Epoch millis of this snapshot. Null if not returned

		) {}