package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

@Builder
@Jacksonized
public record OrderHistoryItem(

		String orderId,               // Broker-assigned parent order ID

		String exchangeOrderId,       // Exchange-assigned order ID. Null until assigned

		String parentOrderId,         // For CO/BO child legs. Null for standalone orders

		String symbol,                // Trading symbol (e.g., "RELIANCE")

		String exchange,              // Canonical exchange code (e.g., "NSE")

		String transactionType,       // BUY or SELL

		String orderType,             // Canonical: MARKET, LIMIT, SL, SL_M

		String product,               // Canonical: CNC, MIS, NRML, MTF

		String variety,               // Canonical: REGULAR, AMO, CO, ICEBERG, AUCTION

		String validity,              // Canonical: DAY, IOC, TTL

		int quantity,                 // Original order quantity

		int filledQuantity,           // Quantity executed so far (0 if none)

		int pendingQuantity,          // Quantity still waiting to fill (0 if complete)

		int cancelledQuantity,        // Quantity cancelled (0 unless partially cancelled)

		Integer discloseQuantity,     // Publicly disclosed quantity. Null if omitted

		Double price,                 // Limit price. Null for MARKET/SL_M orders

		Double triggerPrice,          // Trigger price for SL/SL_M/CO. Null otherwise

		Double averagePrice,          // Average execution price. Null if nothing filled

		Integer validityTtl,          // Lifetime in mins for TTL validity. Null otherwise

		Integer icebergLegs,          // Total legs for ICEBERG. Null otherwise

		Integer icebergQuantity,      // Split quantity for ICEBERG. Null otherwise

		String status,                // OPEN, COMPLETE, PART_TRADED, REJECTED, CANCELLED, PARTIAL_REJECTED

		String statusMessage,         // Human-readable status note. Null if none

		String tag,                   // Optional caller reference (max 20 alphanumeric)

		long orderTimestamp,          // Epoch millis when broker received the order

		Long exchangeTimestamp        // Epoch millis when exchange registered. Null if not yet

		) {}