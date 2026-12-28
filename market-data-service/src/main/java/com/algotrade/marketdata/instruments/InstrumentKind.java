package com.algotrade.marketdata.instruments;

/** What an instrument is to a trader. Brokers list shares, ETFs, bonds and indices all as EQ. */
public enum InstrumentKind {
	STOCK, ETF, INDEX,
	/** A commodity under its own name, see {@link Instrument#commodity}. */
	COMMODITY, FUTURE, OPTION,
	/** Bonds, treasury bills and the like. */
	OTHER
}
