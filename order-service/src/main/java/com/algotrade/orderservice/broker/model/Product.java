package com.algotrade.orderservice.broker.model;

import java.util.Optional;

import com.algotrade.orderservice.instruments.Exchange;

/**
 * Which margin an order uses, and whether the broker closes the position by itself.
 * <ul>
 *   <li>CNC: delivery, equity; never squared off</li>
 *   <li>MIS: intraday; the broker squares the position off before the close</li>
 *   <li>NRML: futures and options carried overnight</li>
 *   <li>MTF: margin trading facility, equity</li>
 * </ul>
 */
public enum Product {
	CNC, MIS, NRML, MTF;

	/** Held overnight without a loan: delivery for shares, NRML for futures and options. */
	public static Product overnight(boolean equity) {
		return equity ? CNC : NRML;
	}

	/** Why the exchange has no such product, at any broker; empty when it has. */
	public Optional<String> refusalOn(Exchange exchange) {
		return switch (this) {
			case CNC, MTF -> exchange.isEquity() ? Optional.empty()
					: Optional.of(this + " is for equity on NSE or BSE, not " + exchange + ".");
			case NRML -> exchange.isEquity() ? Optional.of("NRML is for futures, options, currency and commodity, not "
					+ exchange + " equity.") : Optional.empty();
			case MIS -> Optional.empty(); // intraday: every exchange
		};
	}
}
