package com.algotrade.orderservice.instruments;

import java.util.Locale;
import java.util.Optional;

/**
 * The exchanges AlgoTrade trades on, each with the facts the rest of the code asks about. An
 * instrument is named {@code EXCHANGE:SYMBOL}; {@link #ofInstrument} reads the exchange from it.
 */
public enum Exchange {

	NSE(Kind.EQUITY),
	BSE(Kind.EQUITY),
	NFO(Kind.DERIVATIVE),
	BFO(Kind.DERIVATIVE),
	MCX(Kind.COMMODITY),
	CDS(Kind.CURRENCY),
	BCD(Kind.CURRENCY);

	/** What an exchange lists. */
	public enum Kind {
		/** Shares, ETFs and indices. */
		EQUITY,
		/** Equity and index futures and options. */
		DERIVATIVE,
		/** Commodity futures and options. */
		COMMODITY,
		/** Currency futures and options. */
		CURRENCY
	}

	private final Kind kind;

	Exchange(Kind kind) {
		this.kind = kind;
	}

	public Kind kind() {
		return kind;
	}

	/** Shares: CNC and MTF exist only here. */
	public boolean isEquity() {
		return kind == Kind.EQUITY;
	}

	/**
	 * One quantity is a contract of several units (CRUDEOIL: 100 barrels), so every rupee figure is
	 * price x quantity x the contract's multiplier.
	 */
	public boolean quantityInContracts() {
		return kind == Kind.COMMODITY || kind == Kind.CURRENCY;
	}

	/** The exchange of that name (any case), or empty. */
	public static Optional<Exchange> find(String name) {
		if (name == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(valueOf(name.trim().toUpperCase(Locale.ROOT)));
		} catch (IllegalArgumentException e) {
			return Optional.empty();
		}
	}

	/** The exchange of an {@code EXCHANGE:SYMBOL} instrument, or empty. */
	public static Optional<Exchange> ofInstrument(String instrument) {
		int colon = instrument == null ? -1 : instrument.indexOf(':');
		return colon <= 0 ? Optional.empty() : find(instrument.substring(0, colon));
	}
}
