package com.algotrade.orderservice.market;

import java.util.List;
import java.util.Locale;

import com.algotrade.orderservice.trading.Instruments;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * What the watchlist and the price calls accept: any instrument (EXCHANGE:SYMBOL), or one of the
 * indices below. Indices are not traded, so they are not on the instrument list, and their Kite
 * names have spaces ({@code NSE:NIFTY 50}), which instrument names never have.
 */
public final class MarketNames {

	/** An index: its Kite name and the short label the index strip shows. */
	public record Index(String instrument, String label) {}

	/** The index strip, in this order. */
	public static final List<Index> STRIP = List.of(
			new Index("NSE:NIFTY 50", "NIFTY 50"),
			new Index("NSE:NIFTY BANK", "NIFTY BANK"),
			new Index("BSE:SENSEX", "SENSEX"));

	/** Every index a watchlist may hold. */
	public static final List<Index> INDICES = List.of(
			STRIP.get(0), STRIP.get(1), STRIP.get(2),
			new Index("NSE:NIFTY FIN SERVICE", "FINNIFTY"),
			new Index("NSE:NIFTY MID SELECT", "MIDCPNIFTY"),
			new Index("NSE:INDIA VIX", "INDIA VIX"),
			new Index("BSE:BANKEX", "BANKEX"));

	private MarketNames() {}

	public static boolean isIndex(String name) {
		return INDICES.stream().anyMatch(i -> i.instrument().equals(name));
	}

	/** In capitals, single spaces; an index as Kite names it, or an instrument (else 400 INVALID_INSTRUMENT). */
	public static String normalize(String raw) {
		String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
		if (isIndex(name)) {
			return name;
		}
		if (name.contains(" ")) {
			throw new TradingException(TradingError.INVALID_INSTRUMENT, "Not an index this app knows: " + raw
					+ ". Indices: " + String.join(", ", INDICES.stream().map(Index::instrument).toList()) + ".");
		}
		return Instruments.normalize(name);
	}
}
