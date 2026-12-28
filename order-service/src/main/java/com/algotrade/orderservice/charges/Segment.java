package com.algotrade.orderservice.charges;

import java.util.Locale;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.instruments.Exchange;

/**
 * What a fill is charged as. Equity is intraday, MTF or delivery by its product (MIS, MTF, CNC);
 * derivatives by exchange and contract: a symbol ending in FUT is a future, in CE or PE an option.
 */
public enum Segment {
	EQ_DELIVERY, EQ_INTRADAY, EQ_MTF, FUT, OPT, CUR_FUT, CUR_OPT, COM_FUT, COM_OPT,
	/** An NFO or BFO option bought and exercised at expiry: charged on its intrinsic value (STT). Never a fill's. */
	OPT_EXERCISE;

	/** Options of every kind that trade (an exercise is not a trade). */
	public boolean isOption() {
		return this == OPT || this == CUR_OPT || this == COM_OPT;
	}

	/** A future or an option, not shares. */
	public boolean isDerivative() {
		return this != EQ_DELIVERY && this != EQ_INTRADAY && this != EQ_MTF;
	}

	/** Shares that go into the demat account, unless they are sold the same day. */
	public boolean isDelivery() {
		return this == EQ_DELIVERY || this == EQ_MTF;
	}

	/** @return null for an exchange or contract it cannot tell */
	public static Segment of(String instrument, Product product) {
		if (instrument == null) {
			return null;
		}
		int colon = instrument.indexOf(':');
		if (colon <= 0) {
			return null;
		}
		String exchange = instrument.substring(0, colon).toUpperCase(Locale.ROOT);
		String symbol = instrument.substring(colon + 1).toUpperCase(Locale.ROOT);
		boolean future = symbol.endsWith("FUT");
		boolean option = symbol.endsWith("CE") || symbol.endsWith("PE");
		Exchange.Kind kind = Exchange.find(exchange).map(Exchange::kind).orElse(null);
		if (kind == null) {
			return null;
		}
		return switch (kind) {
			case EQUITY -> product == Product.MIS ? EQ_INTRADAY : product == Product.MTF ? EQ_MTF : EQ_DELIVERY;
			case DERIVATIVE -> future ? FUT : option ? OPT : null;
			case CURRENCY -> future ? CUR_FUT : option ? CUR_OPT : null;
			case COMMODITY -> future ? COM_FUT : option ? COM_OPT : null;
		};
	}

	/** The exchange part of EXCHANGE:SYMBOL. */
	public static String exchangeOf(String instrument) {
		int colon = instrument == null ? -1 : instrument.indexOf(':');
		return colon <= 0 ? "" : instrument.substring(0, colon).toUpperCase(Locale.ROOT);
	}
}
