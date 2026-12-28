package com.algotrade.orderservice.instruments;

/** What an instrument is to a trader (the broker's list calls shares, ETFs, bonds and indices all EQ). */
public enum InstrumentKind {
	STOCK, ETF, INDEX,
	/** A commodity under its own name (MCX:CRUDEOIL): it stands for the contract next to expire, which is what is traded. */
	COMMODITY, FUTURE, OPTION,
	/** Bonds, treasury bills and the like. */
	OTHER
}
