package com.algotrade.orderservice.discipline;

/**
 * Every check the discipline engine makes, each in its {@link Layer}. The code is stored with a plan's
 * checks and sent to the client as it is spelled here ({@link #name()}).
 */
public enum CheckCode {

	// SAFETY: the order can be priced safely
	KILL_SWITCH(Layer.SAFETY),
	MARKET_OPEN(Layer.SAFETY),
	MIS_CUTOFF(Layer.SAFETY),
	PRICE_AVAILABLE(Layer.SAFETY),
	PRICE_BAND(Layer.SAFETY),
	PRICE_FRESH(Layer.SAFETY),

	// INSTRUMENT: the plan makes sense for the instrument
	CHANGE_SHAPE(Layer.INSTRUMENT),
	ENTRY_TRIGGER(Layer.INSTRUMENT),
	LISTED(Layer.INSTRUMENT),
	MULTIPLIER(Layer.INSTRUMENT),
	PLAN_SHAPE(Layer.INSTRUMENT),
	TICK_SIZE(Layer.INSTRUMENT),

	// CAPITAL: money and size
	CAPITAL_UTILIZATION(Layer.CAPITAL),
	DAILY_LOSS(Layer.CAPITAL),
	FREEZE_QUANTITY(Layer.CAPITAL),
	FUNDS(Layer.CAPITAL),
	ICEBERG_LEGS(Layer.CAPITAL),
	OPEN_POSITIONS(Layer.CAPITAL),
	OPTION_COVER(Layer.CAPITAL),
	OPTION_PREMIUM(Layer.CAPITAL),
	POSITION_NOT_RAISED(Layer.CAPITAL),
	POSITION_SIZE(Layer.CAPITAL),
	QUANTITY(Layer.CAPITAL),
	RISK_NOT_RAISED(Layer.CAPITAL),
	RISK_PER_TRADE(Layer.CAPITAL),
	SECTOR(Layer.CAPITAL),
	STOP_TIGHTER(Layer.CAPITAL),
	WEEKLY_LOSS(Layer.CAPITAL),

	// PLAN: worth taking
	REWARD_TO_RISK(Layer.PLAN),

	// BEHAVIOUR: habits
	ENTRIES_PER_DAY(Layer.BEHAVIOUR),
	LOSS_COOLDOWN(Layer.BEHAVIOUR),
	LOSS_STREAK(Layer.BEHAVIOUR),
	REENTRY_WAIT(Layer.BEHAVIOUR);

	private final Layer layer;

	CheckCode(Layer layer) {
		this.layer = layer;
	}

	public Layer layer() {
		return layer;
	}
}
