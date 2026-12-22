package com.algotrade.orderservice.broker;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One instrument as a broker lists it, e.g. NSE INFY or NFO NIFTY26DEC24000CE.
 *
 * @param exchange       NSE, BSE, NFO, BFO, MCX, CDS, ...
 * @param symbol         the trading symbol, as orders name it
 * @param name           the company, or the underlying of a derivative; may be null
 * @param instrumentType EQ, FUT, CE, PE
 * @param segment        the broker's segment, e.g. NFO-OPT
 * @param expiry         derivatives only
 * @param strike         options only
 * @param tickSize       prices must be a multiple of this
 * @param lotSize        quantities must be a multiple of this
 * @param brokerToken    the broker's own id for it (Kite: instrument_token)
 */
public record ListedInstrument(String exchange, String symbol, String name, String instrumentType, String segment,
		LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize, long brokerToken) {

	/** EXCHANGE:SYMBOL, the name plans use. */
	public String instrument() {
		return exchange + ":" + symbol;
	}
}
