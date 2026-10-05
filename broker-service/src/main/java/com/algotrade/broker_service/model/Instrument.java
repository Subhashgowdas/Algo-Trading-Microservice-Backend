package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical tradable instrument (master contract entry).
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Integer/Double/Boolean) so Jackson can omit them when null.
 *
 * Master contract records are generated daily by exchanges/brokers before
 * market open. Cached aggressively in Caffeine L1 for sub-microsecond
 * pre-trade checks.
 *
 * Broker field mapping notes:
 *   - Zerodha returns a lean CSV: symbol, exchange, name, instrumentToken,
 *     exchangeToken, expiry, strike, tickSize, lotSize, instrumentType, segment.
 *   - Upstox adds: isin, shortName, freezeQuantity, mtfEnabled, casEligible,
 *     securityType, precision.
 *   - Dhan adds: series, bracketFlag, coverFlag, asmGsmFlag, asmGsmCategory,
 *     underlyingSymbol, underlyingToken.
 *   - Fyers adds: optionType, isin, underlyingSymbol.
 *   - Angel One returns: token, symbol, name, expiry, strike, lotsize,
 *     instrumenttype, exch_seg, tick_size.
 *
 * Critical adapter mapping: Zerodha's CSV has a single 'name' column that
 * holds the company name for equities and the underlying name for
 * derivatives. Adapters map it to 'name' when instrumentType is EQ/INDEX,
 * and to 'underlyingSymbol' when instrumentType is FUT/CE/PE.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record Instrument(

		// ─── Identity ───────────────────────────────────────────────
		String symbol,                // Trading symbol (e.g., "RELIANCE" or "NIFTY24MAY22000CE")

		String exchange,              // Canonical exchange (NSE, BSE, NFO, BFO, MCX, CDS)

		String name,                  // Company or contract name (e.g., "INFOSYS LTD")

		String shortName,             // Short display name (Upstox, Dhan). Null if not returned

		// ─── Tokens & Identifiers ───────────────────────────────────
		String instrumentToken,       // Broker's internal instrument ID (for WebSocket subscription)

		String exchangeToken,         // Exchange-assigned security token. Null if not returned

		String isin,                  // ISIN for equities. Null for derivatives

		// ─── Classification ─────────────────────────────────────────
		String segment,               // Canonical segment (EQUITY, FNO, MCX, CDS, INDEX)

		String instrumentType,        // EQ, FUT, CE, PE, INDEX, etc.

		String series,                // Exchange series (EQ, BE, BZ, SM, etc.). Null if not returned

		// ─── Trading Parameters ─────────────────────────────────────
		int lotSize,                  // Minimum tradable lot size (1 for equities)

		Double tickSize,              // Minimum price movement (e.g., 0.05, 0.0025). Null if not returned

		Integer precision,            // Decimal precision for price display (2 equity, 4 CDS). Null if not returned

		double multiplier,            // Contract multiplier (1.0 for equity, 100 for crude, 1000 for USDINR)

		Integer freezeQuantity,       // Exchange single-order freeze limit. Null if not returned

		// ─── Derivatives ────────────────────────────────────────────
		String underlyingSymbol,      // Underlying index/stock name (e.g., "NIFTY"). Null for non-derivatives

		String underlyingToken,       // Broker token of underlying for O(1) lookup. Null if not returned

		String expiry,                // Expiry date (ISO-8601 YYYY-MM-DD). Null for non-derivatives

		Double strikePrice,           // Strike price for options. Null for equities/futures

		String optionType,            // CE or PE. Null if not an option

		// ─── Eligibility & Compliance ───────────────────────────────
		Boolean intradayAllowed,      // False for T2T (BE/BZ). Derived from series. Null if broker does not expose

		Boolean mtfEnabled,           // True if eligible for MTF. Null if not returned

		Boolean casEligible,          // True if eligible for Closing Auction Session. Null if not returned

		Boolean bracketFlag,          // True if bracket orders allowed. Null if not returned

		Boolean coverFlag,            // True if cover orders allowed. Null if not returned

		Boolean asmGsmFlag,           // True if under ASM/GSM surveillance. Null if not returned

		String asmGsmCategory,        // Surveillance category/stage (e.g., "GSM Stage 2"). Null if none

		String securityType           // Broker internal security type (NORMAL, SLB, etc.). Null if not returned

		) {}