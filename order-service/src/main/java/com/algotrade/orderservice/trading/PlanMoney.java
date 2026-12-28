package com.algotrade.orderservice.trading;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * What a plan does with its account's money, published as it happens, inside the plan's transaction.
 * Money AlgoTrade keeps itself (paper) moves by these ({@link com.algotrade.orderservice.paper.PaperLedger});
 * a broker that holds the money itself needs none of them.
 */
public sealed interface PlanMoney {

	TradePlan plan();

	Instant at();

	/** Set aside when the plan is accepted, and what more a conversion to another product needs. */
	record Blocked(TradePlan plan, BigDecimal amount, Instant at) implements PlanMoney {}

	/** Given back: {@code blocked} is no longer set aside, and {@code pnl} is the profit (or loss) it made. */
	record Released(TradePlan plan, BigDecimal blocked, BigDecimal pnl, Instant at) implements PlanMoney {}

	/** A fill's charges (negative: a correction given back). */
	record Charged(TradePlan plan, BigDecimal amount, Instant at) implements PlanMoney {}
}
