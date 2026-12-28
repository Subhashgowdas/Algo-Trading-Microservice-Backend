package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * A plan as it stands and the prices asked for it, for {@link DisciplineEngine#reviewChange}.
 *
 * @param open         the entry has filled
 * @param now          the plan's prices
 * @param asked        the new ones; kept as only what differs from {@code now}
 * @param approvedRisk the risk the plan holds now: a change may not raise it (nor a waiting entry's value)
 * @param gttEntry     the entry waits at the broker as a GTT (its price may be far from the market)
 * @param multiplier   exchange units per quantity, as the plan was decided (see {@link Contract})
 */
public record PlanChange(Side side, EntryType entryType, boolean open, PlanPrices now, PlanPrices asked, int quantity,
		BigDecimal approvedRisk, boolean gttEntry, BigDecimal multiplier) {

	public PlanChange {
		asked = asked.changesTo(now);
		multiplier = multiplier == null ? BigDecimal.ONE : multiplier;
	}

	/** The plan's prices once changed. */
	public PlanPrices after() {
		return asked.over(now);
	}

	/** The entry still waits at a price of its own. */
	public boolean waiting() {
		return !open && entryType.waits();
	}
}
