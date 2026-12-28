package com.algotrade.orderservice.market;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.algotrade.orderservice.trading.Instruments;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * What the watchlist and the price calls accept: any instrument (EXCHANGE:SYMBOL), or an index. Kite's index
 * names have spaces ({@code NSE:NIFTY 50}), which the names of tradable instruments never have.
 */
public final class MarketNames {

	/** An index: its Kite name and the short label the index strip shows. */
	public record Index(String instrument, String label) {}

	/** The index strip, in this order. */
	public static final List<Index> STRIP = List.of(
			new Index("NSE:NIFTY 50", "NIFTY 50"),
			new Index("NSE:NIFTY BANK", "NIFTY BANK"),
			new Index("BSE:SENSEX", "SENSEX"));

	/** An index name as Kite writes it: words, digits and spaces after the exchange. */
	private static final Pattern INDEX = Pattern.compile("^[A-Z]{2,6}:[A-Z0-9&_.\\-]+( [A-Z0-9&_.\\-]+)+$");
	private static final int MAX_LENGTH = 67;

	private MarketNames() {}

	/** In capitals, single spaces; an index as Kite names it, or an instrument (else 400 INVALID_INSTRUMENT). */
	public static String normalize(String raw) {
		String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
		if (!name.contains(" ")) {
			return Instruments.normalize(name);
		}
		if (name.length() > MAX_LENGTH || !INDEX.matcher(name).matches()) {
			throw new TradingException(TradingError.INVALID_INSTRUMENT,
					"Write an index as EXCHANGE:NAME, e.g. NSE:NIFTY 50.");
		}
		return name;
	}
}
