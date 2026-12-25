package com.algotrade.orderservice.zerodha;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Zerodha's rules for an order, checked before anything is sent (kite.trade/docs/connect/v3/orders):
 * <ul>
 *   <li>CNC and MTF are equity products (NSE, BSE); NRML is for F&amp;O, currency and commodity</li>
 *   <li>LIMIT and SL carry a price; SL and SL-M a trigger price</li>
 *   <li>TTL carries its minutes (at most a trading day); an after-market order is DAY or IOC</li>
 *   <li>iceberg: 2-50 legs, LIMIT or SL, not on MCX or BCD; an equity one worth at least Rs 1,00,000</li>
 *   <li>disclosed quantity: equity only, and at most the quantity</li>
 * </ul>
 */
final class ZerodhaRules implements BrokerRules {

	/** Every exchange AlgoTrade knows; Zerodha trades on all of them. */
	private static final Set<String> EXCHANGES = Arrays.stream(Exchange.values()).map(Exchange::name)
			.collect(Collectors.toUnmodifiableSet());
	/** Zerodha takes iceberg orders everywhere but MCX and BCD. */
	private static final Set<Exchange> ICEBERG_EXCHANGES = EnumSet.of(Exchange.NSE, Exchange.BSE, Exchange.NFO,
			Exchange.BFO, Exchange.CDS);
	/** An equity iceberg order is worth at least this (F&O: 5 lots, which Zerodha checks itself). */
	static final BigDecimal ICEBERG_MIN_EQUITY_VALUE = new BigDecimal("100000");
	static final int MIN_LEGS = 2;
	static final int MAX_LEGS = 50;
	/** The longest TTL we send: a trading day is 375 minutes. */
	static final int MAX_TTL_MINUTES = 375;
	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");

	private final Product equityProduct;

	/** @param equityProduct an equity plan's product when it names none (CNC or MTF) */
	ZerodhaRules(Product equityProduct) {
		this.equityProduct = equityProduct;
	}

	/** Equity: the configured product. Derivatives, currency and commodity: NRML. */
	@Override
	public Product defaultProduct(String instrument) {
		return isEquity(exchangeOf(instrument)) ? equityProduct : Product.NRML;
	}

	@Override
	public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
		try {
			check(split(instrument)[0], type, options, Integer.MAX_VALUE);
			return Optional.empty();
		} catch (IllegalArgumentException e) {
			return Optional.of("Zerodha would refuse it: " + e.getMessage());
		}
	}

	/** EXCHANGE:SYMBOL as {exchange, symbol}; throws when Zerodha does not trade it. */
	static String[] split(String instrument) {
		String text = instrument == null ? "" : instrument;
		int colon = text.indexOf(':');
		String exchange = colon < 0 ? "" : text.substring(0, colon);
		String symbol = colon < 0 ? "" : text.substring(colon + 1);
		if (!EXCHANGES.contains(exchange) || !SYMBOL.matcher(symbol).matches()) {
			throw new IllegalArgumentException("Zerodha does not trade " + instrument + ".");
		}
		return new String[] { exchange, symbol };
	}

	static boolean isEquity(String exchange) {
		return Exchange.find(exchange).map(Exchange::isEquity).orElse(false);
	}

	private static String exchangeOf(String instrument) {
		String text = instrument == null ? "" : instrument;
		int colon = text.indexOf(':');
		return colon < 0 ? "" : text.substring(0, colon);
	}

	/** Zerodha's rules for the choices; throws with the reason when one is broken. */
	static void check(String exchange, OrderType type, OrderOptions o, int quantity) {
		boolean equity = isEquity(exchange);
		switch (o.product()) {
			case CNC, MTF -> {
				if (!equity) {
					throw new IllegalArgumentException(o.product() + " is for equity on NSE or BSE, not " + exchange + ".");
				}
			}
			case NRML -> {
				if (equity) {
					throw new IllegalArgumentException("NRML is for futures, options, currency and commodity, not " + exchange
							+ " equity.");
				}
			}
			case MIS -> {
				// intraday: every exchange
			}
		}
		if (o.validity() == Validity.TTL) {
			if (o.validityMinutes() == null || o.validityMinutes() < 1 || o.validityMinutes() > MAX_TTL_MINUTES) {
				throw new IllegalArgumentException("a TTL order needs its minutes, 1 to " + MAX_TTL_MINUTES + ".");
			}
		} else if (o.validityMinutes() != null) {
			throw new IllegalArgumentException("minutes go with TTL validity only.");
		}
		if (o.disclosedQuantity() != null) {
			if (!equity) {
				throw new IllegalArgumentException("a disclosed quantity is for equity only.");
			}
			if (o.disclosedQuantity() < 1 || o.disclosedQuantity() > quantity) {
				throw new IllegalArgumentException("the disclosed quantity must be between 1 and the quantity.");
			}
		}
		switch (o.variety()) {
			case ICEBERG -> {
				if (o.icebergLegs() == null || o.icebergLegs() < MIN_LEGS || o.icebergLegs() > MAX_LEGS) {
					throw new IllegalArgumentException("an iceberg order needs " + MIN_LEGS + " to " + MAX_LEGS + " legs.");
				}
				if (quantity < o.icebergLegs()) {
					throw new IllegalArgumentException("an iceberg order needs at least one unit per leg.");
				}
				if (type != OrderType.LIMIT && type != OrderType.SL) {
					throw new IllegalArgumentException("an iceberg order is LIMIT or SL (stop-loss limit), not MARKET or SL-M.");
				}
				if (Exchange.find(exchange).filter(ICEBERG_EXCHANGES::contains).isEmpty()) {
					throw new IllegalArgumentException("iceberg orders are not offered on " + exchange + ".");
				}
			}
			case AMO -> {
				if (o.validity() == Validity.TTL) {
					throw new IllegalArgumentException("minute (TTL) validity is not offered outside market hours: an"
							+ " after-market order is DAY or IOC.");
				}
			}
			case REGULAR -> {
				// no extra fields
			}
			case GTT -> throw new IllegalArgumentException("a GTT is a trigger kept at Zerodha, not an order: it is"
					+ " placed as a GTT.");
		}
		if (o.variety() != Variety.ICEBERG && o.icebergLegs() != null) {
			throw new IllegalArgumentException("legs go with iceberg orders only.");
		}
	}
}
