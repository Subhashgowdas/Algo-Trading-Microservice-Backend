package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical order-book depth level (one price point on the bid or ask side).
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Integer) so Jackson can omit them when null.
 *
 * Most Indian brokers expose 5 levels of market depth via REST APIs.
 * The 20-level depth available on Zerodha's web/mobile is not exposed
 * via API due to exchange restrictions.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record QuoteDepthLevel(

		double price,                 // Price at this depth level

		int quantity,                 // Total pending quantity available at this price

		Integer orderCount            // Number of individual orders at this price. Null if not returned

		) {}