package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

import com.algotrade.orderservice.broker.model.EntryChoices;

/**
 * A trade plan: entry, stop and target. {@code quantity} null: let the engine size it.
 * {@code entryPrice}: LIMIT entries only. {@code choices}: product, and how the entry is placed
 * (the engine does not read them; the broker's capabilities do).
 */
public record PlanRequest(String brokerCode, String instrument, Side side, EntryType entryType,
		BigDecimal entryPrice, BigDecimal stopPrice, BigDecimal targetPrice, Integer quantity, EntryChoices choices) {

	public PlanRequest {
		choices = choices == null ? EntryChoices.NONE : choices;
	}

	/** A plan with the broker's defaults for product and entry. */
	public PlanRequest(String brokerCode, String instrument, Side side, EntryType entryType, BigDecimal entryPrice,
			BigDecimal stopPrice, BigDecimal targetPrice, Integer quantity) {
		this(brokerCode, instrument, side, entryType, entryPrice, stopPrice, targetPrice, quantity, EntryChoices.NONE);
	}

	/** The same plan with its choices resolved. */
	public PlanRequest with(EntryChoices resolved) {
		return new PlanRequest(brokerCode, instrument, side, entryType, entryPrice, stopPrice, targetPrice, quantity,
				resolved);
	}
}
