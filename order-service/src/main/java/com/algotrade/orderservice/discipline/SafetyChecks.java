package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.positive;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Variety;

/** {@link Layer#SAFETY}: the kill switch, intraday hours, and a price we can trust. */
final class SafetyChecks {

	private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm")
			.withZone(ZoneId.of("Asia/Kolkata"));

	private SafetyChecks() {}

	/** @param entry the limit price, or the last price for a market entry (null: unknown) */
	static void add(List<Check> checks, PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			BigDecimal entry, Intraday intraday, Instant now) {
		checks.add(state.killSwitch() == null
				? Check.pass(CheckCode.KILL_SWITCH, "Kill switch is off.")
				: Check.fail(CheckCode.KILL_SWITCH, "Kill switch is on: " + state.killSwitch()));
		if (plan.choices().product() == Product.MIS) {
			checks.add(intraday(intraday, now));
		}
		checks.add(PriceChecks.freshness(quote, plan.instrument(), rules, now));
		BigDecimal last = quote == null ? null : quote.lastPrice();
		if (plan.choices().variety() == Variety.GTT) {
			checks.add(Check.pass(CheckCode.PRICE_BAND, "A GTT entry waits for its price: it may be far from the"
					+ " last price."));
		} else if (plan.entryType() == EntryType.LIMIT && last != null && positive(entry)) {
			checks.add(PriceChecks.band(entry, last, rules));
		}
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
