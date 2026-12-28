package com.algotrade.orderservice.broker;

import java.util.EnumSet;
import java.util.Set;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.trading.OrderType;

/**
 * What holds for an order at every broker because the exchanges, not the brokers, set it. A broker's own
 * {@link com.algotrade.orderservice.broker.port.BrokerRules} add what is particular to it.
 * <ul>
 *   <li>CNC and MTF are equity products (NSE, BSE); NRML is for F&amp;O, currency and commodity</li>
 *   <li>SL-M is not taken for options, nor for anything on BSE, BFO or BCD: SL is used there</li>
 *   <li>disclosed quantity: equity only, and at most the quantity</li>
 * </ul>
 */
public final class ExchangeRules {

	/** BSE takes no SL-M orders in any of its segments. */
	private static final Set<Exchange> NO_STOP_MARKET = EnumSet.of(Exchange.BSE, Exchange.BFO, Exchange.BCD);

	private ExchangeRules() {}

	/** Equity: {@code equityProduct} (CNC or MTF, as the broker is set). Derivatives, currency and commodity: NRML. */
	public static Product defaultProduct(String instrument, Product equityProduct) {
		return Exchange.ofInstrument(instrument).filter(Exchange::isEquity).isPresent() ? equityProduct : Product.NRML;
	}

	/** The order type of a stop: SL-M, or SL where SL-M is not taken. */
	public static OrderType stopType(String instrument) {
		return takesStopMarket(instrument) ? OrderType.SL_M : OrderType.SL;
	}

	/** @throws IllegalArgumentException for an SL-M order where the exchange takes none */
	public static void checkStopMarket(String instrument, OrderType type) {
		if (type == OrderType.SL_M && !takesStopMarket(instrument)) {
			throw new IllegalArgumentException("SL-M orders are not taken for options, nor on BSE. Use SL with a limit price.");
		}
	}

	private static boolean takesStopMarket(String instrument) {
		Segment segment = Segment.of(instrument, null);
		boolean option = segment != null && segment.isOption();
		return !option && Exchange.ofInstrument(instrument).filter(e -> !NO_STOP_MARKET.contains(e)).isPresent();
	}

	/** @throws IllegalArgumentException when the product or the disclosed quantity does not fit the exchange */
	public static void check(Exchange exchange, OrderOptions options, int quantity) {
		options.product().refusalOn(exchange).ifPresent(why -> {
			throw new IllegalArgumentException(why);
		});
		if (options.validity() != Validity.TTL && options.validityMinutes() != null) {
			throw new IllegalArgumentException("minutes go with TTL validity only.");
		}
		Integer disclosed = options.disclosedQuantity();
		if (disclosed != null) {
			if (!exchange.isEquity()) {
				throw new IllegalArgumentException("a disclosed quantity is for equity only.");
			}
			if (disclosed < 1 || disclosed > quantity) {
				throw new IllegalArgumentException("the disclosed quantity must be between 1 and the quantity.");
			}
		}
	}

	/** @throws IllegalArgumentException when there is nothing to trade */
	public static void checkQuantity(int quantity) {
		if (quantity < 1) {
			throw new IllegalArgumentException("the quantity must be at least 1.");
		}
	}
}
