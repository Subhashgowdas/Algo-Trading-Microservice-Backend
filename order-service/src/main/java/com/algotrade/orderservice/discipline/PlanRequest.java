package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * A trade plan as the trader wrote it. {@code quantity} null: let the engine size it.
 * {@code entryPrice}: LIMIT entries only.
 */
public record PlanRequest(String brokerCode, String instrument, Side side, EntryType entryType,
		BigDecimal entryPrice, BigDecimal stopPrice, BigDecimal targetPrice, Integer quantity, String reason) {}
