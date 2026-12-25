package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.HUNDRED;
import static com.algotrade.orderservice.discipline.Amounts.money;
import static com.algotrade.orderservice.discipline.Amounts.plain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Checks on prices, shared by a new plan and a change: a price we can trust, the band, the tick. */
final class PriceChecks {

	private PriceChecks() {}

	/**
	 * PRICE_AVAILABLE when there is no price, else PRICE_FRESH: at most the rules' age.
	 *
	 * @param what the instrument's name in the message
	 */
	static Check freshness(Quote quote, String what, TradingRules rules, Instant now) {
		if (quote == null) {
			return Check.fail(CheckCode.PRICE_AVAILABLE, "No price for " + what + " yet.");
		}
		long age = Math.max(0, Duration.between(quote.at(), now).toSeconds());
		return age <= rules.stalePriceSeconds()
				? Check.pass(CheckCode.PRICE_FRESH, "Price " + money(quote.lastPrice()) + " is " + age + "s old.")
				: Check.fail(CheckCode.PRICE_FRESH, "The latest price is " + age + "s old; at most "
						+ rules.stalePriceSeconds() + "s is allowed.");
	}

	/** A limit price no further from the last price than the rules' band. */
	static Check band(BigDecimal limit, BigDecimal last, TradingRules rules) {
		BigDecimal away = limit.subtract(last).abs().multiply(HUNDRED).divide(last, 2, RoundingMode.HALF_UP);
		return away.compareTo(rules.priceBandPercent()) <= 0
				? Check.pass(CheckCode.PRICE_BAND, "Limit price is " + away + "% from the last price.")
				: Check.fail(CheckCode.PRICE_BAND, "Limit price is " + away + "% from the last price "
						+ money(last) + "; at most " + plain(rules.priceBandPercent()) + "% is allowed.");
	}

	/**
	 * Every named price (entry, stop, target; in order, a null one skipped) a multiple of the tick, or
	 * the broker refuses the order.
	 *
	 * @param advice added to a failure (empty: none)
	 */
	static Check tick(BigDecimal tick, Map<String, BigDecimal> prices, String advice) {
		List<String> off = new ArrayList<>();
		prices.forEach((name, price) -> {
			if (!onTick(price, tick)) {
				off.add(name + " " + plain(price));
			}
		});
		return off.isEmpty()
				? Check.pass(CheckCode.TICK_SIZE, "Prices are on the tick of " + plain(tick) + ".")
				: Check.fail(CheckCode.TICK_SIZE, "Not on the tick of " + plain(tick) + ": " + String.join(", ", off)
						+ "." + advice);
	}

	private static boolean onTick(BigDecimal price, BigDecimal tick) {
		return price == null || price.signum() <= 0 || price.remainder(tick).signum() == 0;
	}
}
