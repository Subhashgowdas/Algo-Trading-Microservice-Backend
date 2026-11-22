package com.algotrade.broker_service.model;

import lombok.Builder;
import lombok.extern.jackson.Jacksonized;

/** 
 * Broker-agnostic executed trade (fill). 
 * Represents a single execution leg of an order.
 */
@Builder
@Jacksonized
public record Trade(

		String tradeId,               // Broker-assigned trade ID

		String exchangeTradeId,       // Exchange-assigned official trade ID. Null if not returned

		String orderId,               // Broker-assigned parent order ID

		String exchangeOrderId,       // Exchange-assigned order ID. Null if not returned

		String symbol,                // Trading symbol

		String exchange,              // Canonical exchange

		String instrumentToken,       // Broker's internal instrument ID. Null if not returned

		String transactionType,       // BUY or SELL

		String orderType,             // Canonical order type (MARKET, LIMIT, SL, SL_M). Null if not returned

		String product,               // Canonical product (CNC, MIS, NRML, MTF)

		String variety,               // Canonical variety (REGULAR, AMO, CO, ICEBERG). Null if not returned

		int quantity,                 // Quantity filled in this trade

		double price,                 // Fill price of this trade (Zerodha: average_price)

		String tag,                   // Echoed from the originating order's tag. Null if none

		long orderTimestamp,          // Epoch millis when the parent order was received

		Long exchangeTimestamp,       // Epoch millis when exchange registered. Null if not returned

		Long fillTimestamp            // Epoch millis when the fill occurred. Null if not returned

		) {}