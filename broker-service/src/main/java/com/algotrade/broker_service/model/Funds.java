package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical account funds and margin details for a single segment.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Double) so Jackson can omit them when null.
 *
 * Indian regulations (SEBI) mandate strict segregation of Equity/F&O and
 * Commodity ledgers. Adapters produce separate Funds instances for each
 * segment. For brokers that do not split funds (Dhan, Angel One), a single
 * Funds record is returned with segment = null (aggregated view).
 *
 * Balance semantics: availableMargin is the net usable balance for new
 * trades. It equals cash + collateral + adhoc + payin − utilised. When a
 * broker does not expose it directly, the adapter computes it.
 *
 * Collateral consistency: when both liquidCollateral and equityCollateral
 * are returned, collateralAmount = liquidCollateral + equityCollateral.
 * If the broker returns only the total, the split fields stay null. If the
 * broker returns only the split, the adapter computes collateralAmount as
 * the sum.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record Funds(

		String segment,                     // Canonical: EQUITY or COMMODITY. Null when broker returns flat funds

		// ─── Core Available Balances ────────────────────────────────
		double availableMargin,             // Net usable balance for new trades (always present)

		Double availableCash,               // Raw cash balance excluding collateral. Null if not returned

		Double liveBalance,                 // Live balance snapshot at the time of the call. Null if not returned

		Double openingBalance,              // Start-of-day balance. Null if not returned

		Double withdrawableBalance,         // Cleared cash available for withdrawal today. Null if not returned

		// ─── Credits & Additions ────────────────────────────────────
		Double payinAmount,                 // Cash transferred into the account today. Null if not returned

		Double collateralAmount,            // Total margin against pledged securities. Null if not returned

		Double liquidCollateral,            // Margin from cash-equivalents (LiquidBees, SGBs, T-bills). Null if not returned

		Double equityCollateral,            // Margin from stock pledges. Null if not returned

		Double adhocMargin,                 // Temporary additional margin granted by broker. Null if not returned

		Double receivableAmount,            // Credit from selling delivery holdings today. Null if not returned

		// ─── Utilisation / Debits ───────────────────────────────────
		Double totalUtilisedMargin,         // Total margin blocked across all open positions. Null if not returned

		Double payoutAmount,                // Cash queued for bank withdrawal today. Null if not returned

		Double spanMargin,                  // Exchange SPAN margin for open F&O. Null if not returned

		Double exposureMargin,              // Exchange Exposure margin for open F&O. Null if not returned

		Double deliveryMargin,              // Margin blocked on delivery sell (e.g. 20% SEBI rule). Null if not returned

		Double optionPremium,               // Premium paid for buying long options (debit). Null if not returned

		Double holdingSales,                // Debits from holding sell positions. Null if not returned

		Double turnover,                    // Debits from intraday turnover/charges. Null if not returned

		// ─── Mark-to-Market P&L ─────────────────────────────────────
		Double m2mRealized,                 // Booked intraday P&L for the day. Null if not returned

		Double m2mUnrealized,               // Unbooked intraday P&L for open positions. Null if not returned

		// ─── Metadata ───────────────────────────────────────────────
		long snapshotTimestamp              // Epoch millis when the adapter fetched this snapshot from the broker

		) {}