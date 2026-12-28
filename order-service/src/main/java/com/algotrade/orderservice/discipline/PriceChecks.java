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
import java.util.Optional;

/** Checks on prices, shared by a new plan and a change: a price we can trust, the shape, the trigger, the band, the tick. */
final class PriceChecks {

	private PriceChecks() {}

	/**
	 * PRICE_AVAILABLE when there is no price, else PRICE_FRESH: at most the rules' age. While the market is
	 * closed no price is newer than its last one, so that one is taken.
	 *
	 * @param what   the instrument's name in the message
	 * @param market null: its exchange's hours are not known
	 */
	static Check freshness(Quote quote, String what, TradingRules rules, MarketSession market, Instant now) {
		if (quote == null) {
			return Check.fail(CheckCode.PRICE_AVAILABLE, "No price for " + what + " yet.");
		}
		if (closed(market)) {
			return Check.pass(CheckCode.PRICE_FRESH, "Judged on the last price before the market closed, "
					+ money(quote.lastPrice()) + ".");
		}
		return isFresh(quote, rules, now)
				? Check.pass(CheckCode.PRICE_FRESH, "The price " + money(quote.lastPrice()) + " is live.")
				: Check.fail(CheckCode.PRICE_FRESH, "Live prices of " + what + " stopped " + ago(quote, now) + " ago. Your rules"
						+ " allow no order on a price older than " + rules.stalePriceSeconds() + " s.");
	}

	static boolean closed(MarketSession market) {
		return market != null && !market.open();
	}

	static boolean isFresh(Quote quote, TradingRules rules, Instant now) {
		return Duration.between(quote.at(), now).toSeconds() <= rules.stalePriceSeconds();
	}

	/** "12 s", "5 min", "3 h", "2 days". */
	static String ago(Quote quote, Instant now) {
		Duration age = Duration.between(quote.at(), now);
		return age.toSeconds() < 120 ? age.toSeconds() + " s" : age.toMinutes() < 120 ? age.toMinutes() + " min"
				: age.toHours() < 48 ? age.toHours() + " h" : age.toDays() + " days";
	}

	/**
	 * Whether stop and target are on their sides of the entry.
	 *
	 * @param first the first price the entry may fill at (a stop-loss entry's trigger): the stop is beyond it
	 * @param worst the worst price it may fill at (its limit): the target is beyond it
	 */
	static boolean shaped(Side side, BigDecimal first, BigDecimal worst, BigDecimal stop, BigDecimal target) {
		return side == Side.LONG ? stop.compareTo(first) < 0 && target.compareTo(worst) > 0
				: stop.compareTo(first) > 0 && target.compareTo(worst) < 0;
	}

	/**
	 * A stop-loss entry waits for the price to come to its trigger: a buy's is above the last price, a sell's
	 * below, or it would go out at once (and the broker refuses it). Its limit is at the trigger or beyond, or
	 * it could not fill when triggered.
	 *
	 * @param limit null: an entry with no limit
	 * @param last  null: not compared (unknown, or an unchanged trigger)
	 */
	static Check trigger(Side side, BigDecimal trigger, BigDecimal limit, BigDecimal last) {
		boolean buy = side == Side.LONG;
		String beyond = buy ? "above" : "below";
		if (last != null && (buy ? trigger.compareTo(last) <= 0 : trigger.compareTo(last) >= 0)) {
			return Check.fail(CheckCode.ENTRY_TRIGGER, "A stop-loss entry to " + (buy ? "buy" : "sell") + " needs its trigger "
					+ beyond + " the last price " + money(last) + ": at " + money(trigger)
					+ " it would go out at once. Use a limit or market entry for that.");
		}
		if (limit != null && (buy ? limit.compareTo(trigger) < 0 : limit.compareTo(trigger) > 0)) {
			return Check.fail(CheckCode.ENTRY_TRIGGER, "The limit " + money(limit) + " must be at the trigger " + money(trigger)
					+ " or " + beyond + " it, or the entry could not fill once triggered.");
		}
		return Check.pass(CheckCode.ENTRY_TRIGGER, "The entry waits until the price comes to " + money(trigger) + ".");
	}

	/**
	 * A limit that would pay far more than the market (or sell for far less) is usually a slip of the finger: it may
	 * be at most the rules' band beyond the price it goes out at (the last one, or the trigger of a stop-loss entry).
	 * On the other side of the market a limit only waits for a better price, however far.
	 *
	 * @param limit   null: the entry has no limit, and there is nothing to check
	 * @param trigger null: it goes out now
	 */
	static Optional<Check> band(Side side, BigDecimal limit, BigDecimal trigger, BigDecimal last, TradingRules rules) {
		BigDecimal from = trigger != null ? trigger : last;
		if (limit == null || from == null || from.signum() <= 0) {
			return Optional.empty();
		}
		boolean buy = side == Side.LONG;
		BigDecimal beyond = buy ? limit.subtract(from) : from.subtract(limit);
		String price = trigger != null ? "the trigger " + money(trigger) : "the last price " + money(last);
		if (beyond.signum() <= 0) {
			return Optional.of(Check.pass(CheckCode.PRICE_BAND, "The limit is at " + price + " or better."));
		}
		BigDecimal away = beyond.multiply(HUNDRED).divide(from, 2, RoundingMode.HALF_UP);
		String where = "The limit is " + away + "% " + (buy ? "above " : "below ") + price;
		return Optional.of(away.compareTo(rules.priceBandPercent()) <= 0
				? Check.pass(CheckCode.PRICE_BAND, where + ".")
				: Check.fail(CheckCode.PRICE_BAND, where + "; at most " + plain(rules.priceBandPercent()) + "% is allowed."));
	}

	/**
	 * Every named price (entry, trigger, stop, target; in order, a null one skipped) a multiple of the tick, or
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
