package com.algotrade.orderservice.broker;

import java.util.regex.Pattern;

import com.algotrade.orderservice.instruments.Exchange;

/** An {@code EXCHANGE:SYMBOL} instrument in its two parts, on an exchange AlgoTrade knows. */
public record InstrumentName(Exchange exchange, String symbol) {

	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");

	/** @throws IllegalArgumentException when it is not one {@code broker} could trade */
	public static InstrumentName parse(String instrument, String broker) {
		int colon = instrument == null ? -1 : instrument.indexOf(':');
		Exchange exchange = Exchange.ofInstrument(instrument).orElse(null);
		String symbol = colon < 0 ? "" : instrument.substring(colon + 1);
		if (exchange == null || !instrument.startsWith(exchange.name() + ":") || !SYMBOL.matcher(symbol).matches()) {
			throw new IllegalArgumentException(broker + " does not trade " + instrument + ".");
		}
		return new InstrumentName(exchange, symbol);
	}

	@Override
	public String toString() {
		return exchange + ":" + symbol;
	}
}
