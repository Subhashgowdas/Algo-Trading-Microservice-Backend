package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical GTT order placement response.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types
 * (Long/Integer) so Jackson can omit them when null and adapters can
 * distinguish "broker did not return this" from a legitimate zero.
 *
 * Zerodha's placement endpoint returns only trigger_id and status. Fields
 * like createdAt, updatedAt, and expiresAt are populated only when the
 * response is built from a detail-fetch endpoint. Adapters may leave them
 * null for a pure placement response.
 *
 * Fields errorCode and message are null on success and populated on failure.
 * The success boolean is a convenience flag for callers that do not want to
 * inspect status or errorCode directly.
 *
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record GttOrderResponse(

		boolean success,              // Quick boolean — true if accepted, false if rejected.
		// On false, errorCode and message describe the failure.

		String triggerId,             // Broker-assigned GTT trigger ID (string form for uniformity)

		String correlationId,         // Echoed from GttOrderRequest.tag for async tracking. Null if none

		String status,                // Canonical: ACTIVE, TRIGGERED, DISABLED, EXPIRED, CANCELLED, REJECTED, DELETED

		String type,                  // Canonical: SINGLE, TWO_LEG

		Long createdAt,               // Epoch millis. Null in placement response

		Long updatedAt,               // Epoch millis. Null if never updated

		Long expiresAt,               // Epoch millis. Null if not applicable

		String errorCode,             // Canonical ErrorCode name. Null on success

		String message                // Human-readable note. Null on success

		) {}