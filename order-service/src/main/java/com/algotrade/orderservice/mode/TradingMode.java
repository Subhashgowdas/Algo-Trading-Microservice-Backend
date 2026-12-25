package com.algotrade.orderservice.mode;

import com.algotrade.orderservice.paper.PaperExchange;

/**
 * The two sides a user trades on, kept wholly apart (see SQL 15). Each has its own database schema
 * with the same tables, so a paper action can neither read nor change a live row, nor the reverse.
 * <p>
 * Which side a request or a job runs on is held by {@link ModeContext}.
 */
public enum TradingMode {

	/** Practice with unreal money: its own plans, orders, book and account. */
	PAPER("paper"),
	/** Real money at a connected broker (ZERODHA, ...). */
	LIVE("live");

	private final String schema;

	TradingMode(String schema) {
		this.schema = schema;
	}

	/** The database schema holding this side's trade tables. */
	public String schema() {
		return schema;
	}

	/** The mode a broker code belongs to: PAPER for the paper broker, LIVE for any real one. */
	public static TradingMode of(String brokerCode) {
		return PaperExchange.CODE.equalsIgnoreCase(brokerCode == null ? null : brokerCode.trim()) ? PAPER : LIVE;
	}
}
