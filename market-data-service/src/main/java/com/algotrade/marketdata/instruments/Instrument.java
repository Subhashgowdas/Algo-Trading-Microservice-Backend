package com.algotrade.marketdata.instruments;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * One instrument on a broker's list, e.g. NSE INFY, NSE "NIFTY 50" (an index) or NFO NIFTY26DEC24000CE.
 *
 * @param token    the broker's number for it: what its live prices are keyed by
 * @param name     the company, or the underlying of a derivative (NIFTY); may be null
 * @param type     EQ, FUT, CE, PE (indices are listed as EQ in segment INDICES), or COM: see {@link #commodity}
 * @param segment  e.g. NSE, NFO-OPT, INDICES
 * @param expiry   derivatives only
 * @param strike   options only
 * @param brokerSymbol what the broker calls it (Fyers: NSE:SBIN-EQ). {@code exchange} and {@code symbol} are the
 *                 same for every broker, so a watchlist, a plan or an alert reads on any of them
 * @param contractSize what the price is multiplied by for one of the quantity (CRUDEOIL: 100 barrels); null when the
 *                 broker's list does not say
 * @param contract a commodity only: the contract it stands for now (MCX:CRUDEOIL27JANFUT)
 */
public record Instrument(long token, String exchange, String symbol, String name, String type, String segment,
		LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize, String brokerSymbol,
		BigDecimal contractSize, String contract) {

	/** One whose list does not say how large a contract is. */
	public Instrument(long token, String exchange, String symbol, String name, String type, String segment,
			LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize, String brokerSymbol) {
		this(token, exchange, symbol, name, type, segment, expiry, strike, tickSize, lotSize, brokerSymbol, null, null);
	}

	/** One the broker calls by its EXCHANGE:SYMBOL name. */
	public Instrument(long token, String exchange, String symbol, String name, String type, String segment,
			LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize) {
		this(token, exchange, symbol, name, type, segment, expiry, strike, tickSize, lotSize, exchange + ":" + symbol);
	}

	/**
	 * A commodity under its own name (MCX:CRUDEOIL), as an index goes by its name: its price is that of
	 * {@code nearest}, the next contract to expire. It never expires, so a watchlist keeps it; what is traded is
	 * {@link #contract}.
	 */
	public static Instrument commodity(Instrument nearest) {
		return new Instrument(nearest.token, nearest.exchange, normalize(nearest.name), nearest.name, COMMODITY,
				COMMODITY_SEGMENT, null, null, nearest.tickSize, nearest.lotSize, nearest.brokerSymbol, nearest.contractSize,
				nearest.instrument());
	}

	/** An EXCHANGE:SYMBOL name as every list keys it: trimmed, in capitals. */
	public static String normalize(String name) {
		return name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
	}

	/** Distinct strikes of a chain, low to high. */
	public static List<BigDecimal> strikes(List<Instrument> chain) {
		TreeSet<BigDecimal> strikes = new TreeSet<>();
		chain.forEach(i -> strikes.add(i.strike()));
		return List.copyOf(strikes);
	}

	/** EXCHANGE:SYMBOL, the name every service uses. */
	public String instrument() {
		return exchange + ":" + symbol;
	}

	/** The instrument types, and the segment indices are in. */
	public static final String SHARE = "EQ";
	public static final String CALL = "CE";
	public static final String PUT = "PE";
	public static final String FUTURE = "FUT";
	public static final String INDEX_SEGMENT = "INDICES";
	public static final String COMMODITY = "COM";
	public static final String COMMODITY_SEGMENT = "COMMODITIES";

	public boolean isIndex() {
		return INDEX_SEGMENT.equals(segment);
	}

	public boolean isOption() {
		return CALL.equals(type) || PUT.equals(type);
	}

	public boolean isCall() {
		return CALL.equals(type);
	}

	public boolean isFuture() {
		return FUTURE.equals(type);
	}

	public boolean isCommodity() {
		return COMMODITY.equals(type);
	}

	/** Derivatives carry open interest, and a commodity that of the contract it stands for. */
	public boolean hasOpenInterest() {
		return isOption() || isFuture() || isCommodity();
	}
}
