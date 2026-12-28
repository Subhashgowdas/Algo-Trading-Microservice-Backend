package com.algotrade.notification.clients;

/** The two sides of trading; order-service keeps them apart, and so does every email. */
public enum TradingMode {

	LIVE("Live"), PAPER("Paper");

	private final String label;

	TradingMode(String label) {
		this.label = label;
	}

	public String label() {
		return label;
	}
}
