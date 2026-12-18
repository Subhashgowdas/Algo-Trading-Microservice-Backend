package com.algotrade.orderservice.discipline;

/** The five layers of checks, in the order they run. */
public enum Layer {
	/** The order can be priced safely: a fresh price, a limit price near it. */
	SAFETY,
	/** The plan makes sense: stop and target on the right sides of the entry. */
	INSTRUMENT,
	/** Money: risk per trade, position size, funds, open positions, loss budgets. */
	CAPITAL,
	/** The plan is a plan: a written reason and enough reward for the risk. */
	PLAN,
	/** Habits: entries per day, pause after a loss, losing streak, re-entry wait. */
	BEHAVIOUR
}
