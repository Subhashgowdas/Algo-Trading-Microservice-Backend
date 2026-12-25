package com.algotrade.marketdata.instruments;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * One instrument on Kite's list, e.g. NSE INFY, NSE "NIFTY 50" (an index) or NFO NIFTY26DEC24000CE.
 *
 * @param token    Kite's instrument_token: what the ticker and historical candles use
 * @param name     the company, or the underlying of a derivative (NIFTY); may be null
 * @param type     EQ, FUT, CE, PE (indices are listed as EQ in segment INDICES)
 * @param segment  e.g. NSE, NFO-OPT, INDICES
 * @param expiry   derivatives only
 * @param strike   options only
 */
public record Instrument(long token, String exchange, String symbol, String name, String type, String segment,
		LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize) {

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

	/** Kite's instrument types and the segment its indices are in. */
	public static final String CALL = "CE";
	public static final String PUT = "PE";
	public static final String FUTURE = "FUT";
	public static final String INDEX_SEGMENT = "INDICES";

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

	/** Derivatives carry open interest. */
	public boolean hasOpenInterest() {
		return isOption() || isFuture();
	}
}
