package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

@Builder
@Jacksonized
public record OrderResponse(

		String orderId,               // Broker-assigned parent order ID

		String exchangeOrderId,       // Exchange-assigned order ID. Null until assigned

		String correlationId,         // Echoed from OrderRequest.tag

		String parentOrderId,         // For CO/BO child orders. Null for standalone

		String status,                // See class Javadoc for valid values

		int filledQuantity,           // Quantity successfully executed (0 if none)

		int pendingQuantity,          // Remaining quantity waiting to be filled

		Double averagePrice,          // Average execution price. Null if nothing filled yet

		String errorCode,             // Canonical ErrorCode name. Null on success

		String message,               // Human-readable rejection reason or broker note

		long orderTimestamp,          // Epoch millis when broker received the API request

		Long exchangeTimestamp        // Epoch millis when exchange registered. Null if not yet

		) {}