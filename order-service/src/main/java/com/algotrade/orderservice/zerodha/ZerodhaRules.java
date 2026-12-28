package com.algotrade.orderservice.zerodha;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

import com.algotrade.orderservice.broker.ExchangeRules;
import com.algotrade.orderservice.broker.InstrumentName;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerRules;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Zerodha's rules for an order, checked before anything is sent (kite.trade/docs/connect/v3/orders):
 * the exchanges' own ({@link ExchangeRules}), and
 * <ul>
 *   <li>LIMIT and SL carry a price; SL and SL-M a trigger price</li>
 *   <li>TTL carries its minutes (at most a trading day); an after-market order is DAY or IOC</li>
 *   <li>iceberg: 2-50 legs, LIMIT or SL, not on MCX or BCD; an equity one worth at least Rs 1,00,000</li>
 * </ul>
 */
final class ZerodhaRules implements BrokerRules {

	/** Zerodha takes iceberg orders everywhere but MCX and BCD. */
	private static final Set<Exchange> ICEBERG_EXCHANGES = EnumSet.of(Exchange.NSE, Exchange.BSE, Exchange.NFO,
			Exchange.BFO, Exchange.CDS);
	/** An equity iceberg order is worth at least this (F&O: 5 lots, which Zerodha checks itself). */
	static final BigDecimal ICEBERG_MIN_EQUITY_VALUE = new BigDecimal("100000");
	static final int MIN_LEGS = 2;
	static final int MAX_LEGS = 50;
	/** The longest TTL we send: a trading day is 375 minutes. */
	static final int MAX_TTL_MINUTES = 375;

	private final Product equityProduct;

	/** @param equityProduct an equity plan's product when it names none (CNC or MTF) */
	ZerodhaRules(Product equityProduct) {
		this.equityProduct = equityProduct;
	}

	@Override
	public Product defaultProduct(String instrument) {
		return ExchangeRules.defaultProduct(instrument, equityProduct);
	}

	@Override
	public Optional<String> refusal(String instrument, OrderType type, OrderOptions options) {
		try {
			check(name(instrument).exchange(), type, options, Integer.MAX_VALUE);
			ExchangeRules.checkStopMarket(instrument, type);
			return Optional.empty();
		} catch (IllegalArgumentException e) {
			return Optional.of("Zerodha would refuse it: " + e.getMessage());
		}
	}

	@Override
	public OrderType stopType(String instrument) {
		return ExchangeRules.stopType(instrument);
	}

	/** Its two parts; throws when Zerodha does not trade it. */
	static InstrumentName name(String instrument) {
		return InstrumentName.parse(instrument, "Zerodha");
	}

	/** Zerodha's rules for the choices; throws with the reason when one is broken. */
	static void check(Exchange exchange, OrderType type, OrderOptions o, int quantity) {
		ExchangeRules.check(exchange, o, quantity);
		if (o.validity() == Validity.TTL
				&& (o.validityMinutes() == null || o.validityMinutes() < 1 || o.validityMinutes() > MAX_TTL_MINUTES)) {
			throw new IllegalArgumentException("a TTL order needs its minutes, 1 to " + MAX_TTL_MINUTES + ".");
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
				if (!ICEBERG_EXCHANGES.contains(exchange)) {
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
