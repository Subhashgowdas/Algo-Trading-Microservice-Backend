package com.algotrade.orderservice.broker;

import java.time.LocalTime;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.trading.OrderType;

/**
 * What one broker is and offers, as facts shared code reads instead of asking which broker it is.
 * A new broker is a new profile and its ports; nothing above them changes. The ticket and the plan
 * checks read the lists, so nobody is offered what the broker cannot do.
 *
 * @param code             the code plans carry, e.g. ZERODHA or PAPER
 * @param simulated        no real money moves: AlgoTrade keeps the account itself (paper)
 * @param pricedAs         the broker whose prices, charges, contract sizes and instrument list apply:
 *                         the broker itself, or the feed a simulated broker trades on (null: none set)
 * @param maxModifications how many times one order may be changed
 * @param ordersPerSecond  how many orders a second the broker takes from one login
 * @param freezeHandling   an order above the exchange's freeze quantity: refused, or sliced by the broker
 * @param squareOff        exchange to the time the broker squares intraday positions off; an exchange
 *                         missing here takes no intraday plans
 */
public record BrokerProfile(String code, boolean simulated, String pricedAs, Set<OrderType> orderTypes,
		Set<Variety> varieties, Set<Product> products, Set<Validity> validities, int maxModifications,
		int ordersPerSecond, FreezeHandling freezeHandling, Map<String, LocalTime> squareOff) {

	private static final Pattern CODE = Pattern.compile("[A-Z][A-Z0-9_]{1,19}");

	public BrokerProfile {
		if (code == null || !CODE.matcher(code).matches()) {
			throw new IllegalArgumentException("A broker code is 2-20 capital letters, digits or _: " + code);
		}
		if (maxModifications < 0 || ordersPerSecond < 1) {
			throw new IllegalArgumentException(code + ": modifications must be 0 or more and orders a second 1 or more");
		}
		orderTypes = Set.copyOf(orderTypes);
		varieties = Set.copyOf(varieties);
		products = Set.copyOf(products);
		validities = Set.copyOf(validities);
		squareOff = Map.copyOf(squareOff);
		if (freezeHandling == null) {
			throw new IllegalArgumentException(code + ": freezeHandling is required");
		}
	}

	/** Whether {@code code} is shaped like a broker code (2-20 capital letters, digits or _). */
	public static boolean isCode(String code) {
		return code != null && CODE.matcher(code).matches();
	}

	/** The broker as messages name it: ZERODHA is "Zerodha", PAPER "Paper". */
	public String name() {
		return name(code);
	}

	/** A broker code as messages name it. */
	public static String name(String code) {
		if (code == null || code.isEmpty()) {
			return code;
		}
		return code.charAt(0) + code.substring(1).toLowerCase(Locale.ROOT);
	}

	/** The broker whose prices, charges and contracts apply to this account. */
	public String marketCode() {
		return simulated ? pricedAs : code;
	}

	/** Why this broker cannot take the order, or empty when it can. */
	public Optional<String> refusal(OrderType type, OrderOptions options) {
		if (!orderTypes.contains(type)) {
			return Optional.of(name() + " does not take " + type + " orders.");
		}
		if (!varieties.contains(options.variety())) {
			return Optional.of(name() + " does not take " + options.variety() + " orders.");
		}
		if (!products.contains(options.product())) {
			return Optional.of(name() + " does not take the " + options.product() + " product.");
		}
		if (!validities.contains(options.validity())) {
			return Optional.of(name() + " does not take " + options.validity() + " validity.");
		}
		return Optional.empty();
	}
}
