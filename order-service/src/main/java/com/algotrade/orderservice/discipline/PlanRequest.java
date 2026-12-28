package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

import com.algotrade.orderservice.broker.model.EntryChoices;

/**
 * A trade plan: entry, stop and target. {@code quantity} null: let the engine size it.
 * {@code entryPrice}: the limit of a LIMIT or SL entry; {@code entryTrigger}: the trigger of an SL or SL_M one
 * (each null for the others). {@code choices}: product, and how the entry is placed (the engine does not
 * read them; the broker's capabilities do).
 */
public record PlanRequest(String brokerCode, String instrument, Side side, EntryType entryType,
		BigDecimal entryPrice, BigDecimal entryTrigger, BigDecimal stopPrice, BigDecimal targetPrice, Integer quantity,
		EntryChoices choices) {

	public PlanRequest {
		entryPrice = entryType.hasLimit() ? entryPrice : null;
		entryTrigger = entryType.hasTrigger() ? entryTrigger : null;
		choices = choices == null ? EntryChoices.NONE : choices;
	}

	/** A plan whose entry has no trigger. */
	public PlanRequest(String brokerCode, String instrument, Side side, EntryType entryType, BigDecimal entryPrice,
			BigDecimal stopPrice, BigDecimal targetPrice, Integer quantity, EntryChoices choices) {
		this(brokerCode, instrument, side, entryType, entryPrice, null, stopPrice, targetPrice, quantity, choices);
	}

	/** A plan with the broker's defaults for product and entry. */
	public PlanRequest(String brokerCode, String instrument, Side side, EntryType entryType, BigDecimal entryPrice,
			BigDecimal stopPrice, BigDecimal targetPrice, Integer quantity) {
		this(brokerCode, instrument, side, entryType, entryPrice, stopPrice, targetPrice, quantity, EntryChoices.NONE);
	}

	/** The same plan with its choices resolved. */
	public PlanRequest with(EntryChoices resolved) {
		return new PlanRequest(brokerCode, instrument, side, entryType, entryPrice, entryTrigger, stopPrice, targetPrice,
				quantity, resolved);
	}

	/** The price its risk and money are counted at, given the last price (null: unknown). */
	public BigDecimal judgedPrice(BigDecimal last) {
		return entryType.judgedAt(entryPrice, entryTrigger, last);
	}
}
