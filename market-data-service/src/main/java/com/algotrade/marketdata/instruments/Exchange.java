package com.algotrade.marketdata.instruments;

import java.util.Locale;
import java.util.Optional;

/** The exchanges instruments are listed on. */
public enum Exchange {
	NSE(null, false), BSE(null, false),
	NFO(NSE, true), BFO(BSE, true),
	MCX(null, true), CDS(null, true), BCD(null, true);

	private final Exchange cash;
	private final boolean options;

	Exchange(Exchange cash, boolean options) {
		this.cash = cash;
		this.options = options;
	}

	/** The cash market whose stocks and indices this exchange's derivatives are on (NFO: NSE). */
	public Optional<Exchange> cash() {
		return Optional.ofNullable(cash);
	}

	/** Whether options are listed here. */
	public boolean hasOptions() {
		return options;
	}

	/** The exchange of this name, case ignored; empty for a name not listed. */
	public static Optional<Exchange> find(String name) {
		if (name == null || name.isBlank()) {
			return Optional.empty();
		}
		try {
			return Optional.of(valueOf(name.trim().toUpperCase(Locale.ROOT)));
		} catch (IllegalArgumentException e) {
			return Optional.empty();
		}
	}
}
