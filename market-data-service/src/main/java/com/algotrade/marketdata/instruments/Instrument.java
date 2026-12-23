package com.algotrade.marketdata.instruments;

import java.math.BigDecimal;
import java.time.LocalDate;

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

	/** EXCHANGE:SYMBOL, the name every service uses. */
	public String instrument() {
		return exchange + ":" + symbol;
	}

	public boolean isIndex() {
		return "INDICES".equals(segment);
	}

	public boolean isOption() {
		return "CE".equals(type) || "PE".equals(type);
	}

	public boolean isCall() {
		return "CE".equals(type);
	}

	public boolean isFuture() {
		return "FUT".equals(type);
	}

	/** Derivatives carry open interest. */
	public boolean hasOpenInterest() {
		return isOption() || isFuture();
	}
}
