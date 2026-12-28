package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.positive;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Variety;

/** {@link Layer#SAFETY}: the kill switch, the market's and intraday hours, and a price we can trust. */
final class SafetyChecks {

	private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm")
			.withZone(ZoneId.of("Asia/Kolkata"));

	private SafetyChecks() {}

	/**
	 * @param entry  the price the entry is judged at (null: unknown)
	 * @param market whether its exchange trades now (null: not known, and not checked)
	 */
	static void add(List<Check> checks, PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			BigDecimal entry, Intraday intraday, MarketSession market, Instant now) {
		checks.add(killSwitch(state));
		if (market != null) {
			checks.add(market(market, plan.choices().variety()));
		}
		if (plan.choices().product() == Product.MIS) {
			checks.add(intraday(intraday, now));
		}
		checks.add(PriceChecks.freshness(quote, plan.instrument(), rules, market, now));
		BigDecimal last = quote == null ? null : quote.lastPrice();
		if (plan.choices().variety() == Variety.GTT) {
			checks.add(Check.pass(CheckCode.PRICE_BAND, "A GTT entry waits for its price: it may be far from the"
					+ " last price."));
		} else if (last != null && positive(entry)) {
			PriceChecks.band(plan.side(), plan.entryPrice(), plan.entryTrigger(), last, rules).ifPresent(checks::add);
		}
	}

	static Check killSwitch(AccountState state) {
		return state.killSwitch() == null
				? Check.pass(CheckCode.KILL_SWITCH, "Kill switch is off.")
				: Check.fail(CheckCode.KILL_SWITCH, "Kill switch is on: " + state.killSwitch());
	}

	/** An order for now needs an open market; one that waits for it (AMO, GTT) does not. */
	static Check market(MarketSession market, Variety variety) {
		if (market.open()) {
			return variety == Variety.AMO
					? Check.fail(CheckCode.MARKET_OPEN, "The market is open until " + market.until()
							+ ": an after-market order (AMO) is for when it is closed. Use a regular order.")
					: Check.pass(CheckCode.MARKET_OPEN, "The market is open until " + market.until() + ".");
		}
		String closed = "The market is closed until " + market.until() + ".";
		if (variety == Variety.AMO || variety == Variety.GTT) {
			return Check.pass(CheckCode.MARKET_OPEN, closed + " Your order waits for it.");
		}
		return market.practice()
				? Check.pass(CheckCode.MARKET_OPEN, closed + " Paper fills at the last price meanwhile, so you can practise.")
				: Check.fail(CheckCode.MARKET_OPEN, closed + (variety == null ? " Place it then."
						: " Place it then, or leave an after-market order (AMO) or a GTT now."));
	}

	/** An intraday entry only while there is time left before our exit (shown in IST). */
	static Check intraday(Intraday intraday, Instant now) {
		if (intraday == null) {
			return Check.fail(CheckCode.MIS_CUTOFF, "No square-off time is known for this exchange: use a"
					+ " delivery or carry-forward product.");
		}
		String times = " AlgoTrade closes it at " + HH_MM.format(intraday.exitAt()) + ", before the broker's "
				+ HH_MM.format(intraday.squareOffAt()) + " square-off.";
		return now.isBefore(intraday.entriesUntil())
				? Check.pass(CheckCode.MIS_CUTOFF, "Intraday entries are open until "
						+ HH_MM.format(intraday.entriesUntil()) + "." + times)
				: Check.fail(CheckCode.MIS_CUTOFF, "Intraday entries closed at "
						+ HH_MM.format(intraday.entriesUntil()) + "." + times);
	}
}
