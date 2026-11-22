package com.algotrade.broker_service.model;

import java.util.Map;
import java.util.Set;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical user profile captured from a broker's profile endpoint after OAuth.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Boolean) so Jackson can omit them when null and adapters can distinguish
 * "broker did not return this" from a legitimate false.
 *
 * Capability fields use Set<String> for O(1) membership checks on the hot path.
 *
 * Sensitivity: PII (PAN, Aadhaar, bank details, DOB, KYC, address) is NOT
 * modelled as typed fields. Such data, when returned by a broker, is preserved
 * only inside rawProfile for audit and future needs. Typed fields are limited
 * to capability and identity data used for trading decisions and UI.
 *
 * Response-side model — constructed by adapters from broker responses.
 */
@Builder
@Jacksonized
public record BrokerProfile(

		// ─── Identity & Display ─────────────────────────────────────
		String brokerUserId,                 // Broker-issued client ID / UCC (e.g., "AB1234")
		String userName,                     // Registered full name
		String userShortName,                // Short display name. Null if broker does not return
		String email,                        // Registered email
		String userType,                     // "individual", "investor", "HUF". Null if not returned
		String avatarUrl,                    // Profile picture URL. Null if not returned
		Boolean isActive,                    // Broker-side account active flag. Null if not returned

		// ─── Trading Capabilities ───────────────────────────────────
		Set<String> enabledExchanges,        // Canonical exchanges: {"NSE", "BSE", "NFO", ...}
		Set<String> enabledProducts,         // Canonical products: {"CNC", "MIS", "NRML", ...}
		Set<String> enabledOrderTypes,       // Canonical order types: {"MARKET", "LIMIT", ...}

		// ─── Compliance & Feature Flags ─────────────────────────────
		Boolean poaEnabled,                  // Upstox-specific. Null if broker does not expose
		Boolean ddpiEnabled,                 // Upstox-specific. Null if broker does not expose
		Boolean mtfEnabled,                  // Derived: MTF in enabledProducts. Null if unknown

		// ─── Full Raw Response (audit & future migration) ───────────
		Map<String, Object> rawProfile       // Preserves every field the broker returned

		) {}