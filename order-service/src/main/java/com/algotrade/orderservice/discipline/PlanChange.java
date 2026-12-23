package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * A plan as it stands and the prices asked for it (null: unchanged), for
 * {@link DisciplineEngine#reviewChange}.
 *
 * @param open         the entry has filled (then {@code fillPrice} is set)
 * @param entryPrice   the limit of a waiting LIMIT entry; null for MARKET
 * @param approvedRisk the risk the plan holds now: a change may not raise it
 * @param blocked      the money set aside for a waiting entry: a change may not raise it
 * @param gttEntry     the entry waits at the broker as a GTT (its price may be far from the market)
 * @param multiplier   exchange units per quantity, as the plan was decided (see {@link Contract})
 */
public record PlanChange(Side side, EntryType entryType, boolean open, BigDecimal entryPrice, BigDecimal fillPrice,
		BigDecimal stopPrice, BigDecimal targetPrice, int quantity, BigDecimal approvedRisk, BigDecimal blocked,
		BigDecimal newEntry, BigDecimal newStop, BigDecimal newTarget, boolean gttEntry, BigDecimal multiplier) {

	public PlanChange {
		multiplier = multiplier == null ? BigDecimal.ONE : multiplier;
	}

	public PlanChange(Side side, EntryType entryType, boolean open, BigDecimal entryPrice, BigDecimal fillPrice,
			BigDecimal stopPrice, BigDecimal targetPrice, int quantity, BigDecimal approvedRisk, BigDecimal blocked,
			BigDecimal newEntry, BigDecimal newStop, BigDecimal newTarget, boolean gttEntry) {
		this(side, entryType, open, entryPrice, fillPrice, stopPrice, targetPrice, quantity, approvedRisk, blocked,
				newEntry, newStop, newTarget, gttEntry, BigDecimal.ONE);
	}

	public PlanChange(Side side, EntryType entryType, boolean open, BigDecimal entryPrice, BigDecimal fillPrice,
			BigDecimal stopPrice, BigDecimal targetPrice, int quantity, BigDecimal approvedRisk, BigDecimal blocked,
			BigDecimal newEntry, BigDecimal newStop, BigDecimal newTarget) {
		this(side, entryType, open, entryPrice, fillPrice, stopPrice, targetPrice, quantity, approvedRisk, blocked,
				newEntry, newStop, newTarget, false);
	}

	public boolean entryChanged() {
		return newEntry != null && (entryPrice == null || newEntry.compareTo(entryPrice) != 0);
	}

	public boolean stopChanged() {
		return newStop != null && newStop.compareTo(stopPrice) != 0;
	}

	public boolean targetChanged() {
		return newTarget != null && newTarget.compareTo(targetPrice) != 0;
	}

	public BigDecimal entryAfter() {
		return entryChanged() ? newEntry : entryPrice;
	}

	public BigDecimal stopAfter() {
		return stopChanged() ? newStop : stopPrice;
	}

	public BigDecimal targetAfter() {
		return targetChanged() ? newTarget : targetPrice;
	}
}
