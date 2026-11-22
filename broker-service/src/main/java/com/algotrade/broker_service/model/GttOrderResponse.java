package com.algotrade.broker_service.model;

import java.util.List;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/**
 * Canonical GTT placement, modification, and cancellation response.
 *
 * Rule: Required fields use primitives. Optional fields use boxed types.
 * Response-side model — no Bean Validation applies.
 */
@Builder
@Jacksonized
public record GttOrderResponse(

		boolean success,                  // True if accepted, false if rejected

		String triggerId,                 // Broker-assigned GTT trigger ID

		String correlationId,             // Echoed from GttOrderRequest.tag. Null if none

		String status,                    // ACTIVE, TRIGGERED, DISABLED, EXPIRED, CANCELLED, REJECTED, DELETED

		String type,                      // SINGLE or OCO

		Long createdAt,                   // Epoch millis. Null in placement response

		Long updatedAt,                   // Epoch millis. Null if never updated

		Long expiresAt,                   // Epoch millis. Null if not applicable

		List<GttLeg> legs,                // Order legs with embedded trigger info. Null if not returned

		String errorCode,                 // Canonical ErrorCode name. Null on success

		String message                    // Human-readable note. Null on success

		) {}