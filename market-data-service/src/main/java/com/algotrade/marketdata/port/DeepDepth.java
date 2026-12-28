package com.algotrade.marketdata.port;

import java.util.function.Function;
import java.util.function.Predicate;

import com.algotrade.marketdata.instruments.Instrument;

/**
 * A broker's deeper order book, on a live socket of its own that takes only a few instruments.
 *
 * @param gives    the instruments the broker has it for; the others keep the five levels of the price socket
 * @param levels   how many levels a side are shown
 * @param protocol how that socket is spoken to
 */
public record DeepDepth(Predicate<Instrument> gives, int levels, Function<InstrumentCatalog, TickerProtocol> protocol) {}
