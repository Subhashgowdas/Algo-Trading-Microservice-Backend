package com.algotrade.orderservice.trading;

import java.util.Locale;
import java.util.regex.Pattern;

/** Instrument names: EXCHANGE:SYMBOL in capitals, e.g. NSE:RELIANCE, NFO:NIFTY26DEC24000CE. */
public final class Instruments {

	private static final Pattern NAME = Pattern.compile("^[A-Z]{2,6}:[A-Z0-9&_.\\-]{1,40}$");

	private Instruments() {}

	public static String normalize(String raw) {
		String name = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
		if (!NAME.matcher(name).matches()) {
			throw new TradingException(TradingError.INVALID_INSTRUMENT,
					"Write the instrument as EXCHANGE:SYMBOL, e.g. NSE:RELIANCE.");
		}
		return name;
	}
}
