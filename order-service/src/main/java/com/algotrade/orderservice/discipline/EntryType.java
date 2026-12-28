package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;

/**
 * How a plan enters. MARKET: at the current price. LIMIT: at the entry price or better. SL: a limit order sent
 * once the price comes to the trigger (a buy above the market, a sell below). SL_M: a market order then.
 */
public enum EntryType {

	MARKET(false, false),
	LIMIT(true, false),
	SL(true, true),
	SL_M(false, true);

	private final boolean limit;
	private final boolean trigger;

	EntryType(boolean limit, boolean trigger) {
		this.limit = limit;
		this.trigger = trigger;
	}

	/** Carries an entry price: the worst it fills at. */
	public boolean hasLimit() {
		return limit;
	}

	/** Carries a trigger: nothing is sent to the market until the price comes to it. */
	public boolean hasTrigger() {
		return trigger;
	}

	/** Waits for a price of its own, so it can be changed while it waits; a market entry has none. */
	public boolean waits() {
		return limit || trigger;
	}

	/** The price risk and money are counted at: the limit, else the trigger, else {@code last}. */
	public BigDecimal judgedAt(BigDecimal entryPrice, BigDecimal entryTrigger, BigDecimal last) {
		return limit ? entryPrice : trigger ? entryTrigger : last;
	}
}
