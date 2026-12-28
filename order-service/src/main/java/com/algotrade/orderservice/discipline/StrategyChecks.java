package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import com.algotrade.orderservice.broker.model.Product;

/**
 * A strategy judged as one trade: its legs must each be tradable, and what counts is the margin of all of them
 * together, their combined risk and the strategy's own stop-loss. The money limits are those of a single plan
 * ({@link CapitalChecks}); reward to risk is not asked for, since a strategy that sells options earns less than it
 * can lose by design, and more often.
 */
final class StrategyChecks {

	private StrategyChecks() {}

	/**
	 * @param margin   for all legs together, as one unit
	 * @param intraday today's times for an intraday (MIS) strategy; null otherwise
	 * @param market   whether its exchange trades now; null: not known, and not checked
	 */
	static StrategyDecision decide(StrategyRequest strategy, TradingRules rules, AccountState state, Margin margin,
			Intraday intraday, MarketSession market, Instant now) {
		List<Check> checks = new ArrayList<>();
		checks.add(SafetyChecks.killSwitch(state));
		if (market != null) {
			checks.add(SafetyChecks.market(market, null));
		}
		if (strategy.product() == Product.MIS) {
			checks.add(SafetyChecks.intraday(intraday, now));
		}
		boolean priced = prices(checks, strategy, rules, market, now);
		legs(checks, strategy);

		Budgets budgets = Budgets.of(rules, state);
		StrategyRisk risk = priced ? StrategyRisk.of(strategy.legs()) : null;
		BigDecimal atRisk = risk == null ? null : risk.with(strategy.stopLoss());
		BigDecimal needed = margin.known() ? margin.perUnit(strategy.premiumPaid()).setScale(2, RoundingMode.HALF_UP) : null;
		BigDecimal contractValue = strategy.contractValue().setScale(2, RoundingMode.HALF_UP);
		if (risk != null) {
			checks.add(cover(risk, rules));
			checks.add(shape(atRisk));
			if (atRisk != null) {
				checks.add(CapitalChecks.riskPerTrade(atRisk, rules, budgets));
				checks.add(CapitalChecks.lossBudget(CheckCode.DAILY_LOSS, "today's", atRisk, budgets.dailyRemaining(),
						budgets.dailyLimit()));
				checks.add(CapitalChecks.lossBudget(CheckCode.WEEKLY_LOSS, "this week's", atRisk, budgets.weeklyRemaining(),
						budgets.weeklyLimit()));
			}
			checks.add(CapitalChecks.funds(margin, needed, budgets, rules, state));
			if (needed != null) {
				checks.add(CapitalChecks.utilization("margin or premium of all legs", needed, budgets, rules));
				CapitalChecks.sector(checks, state.sector(), needed, budgets, rules);
			}
			BigDecimal premium = strategy.premiumPaid();
			if (premium.signum() > 0) {
				checks.add(OptionChecks.premium(rules, budgets, premium));
			}
		}
		checks.add(CapitalChecks.openPositions(state, rules, null));
		BehaviourChecks.habits(checks, rules, state, now);
		return new StrategyDecision(checks.stream().allMatch(Check::passed), atRisk, risk == null ? null : risk.maxLoss(),
				risk == null ? null : risk.premium(), contractValue, needed, budgets.availableMargin(), List.copyOf(checks));
	}

	/**
	 * One check for the prices of all legs, naming those that are wrong.
	 *
	 * @return whether every leg has a price (then the strategy can be counted)
	 */
	private static boolean prices(List<Check> checks, StrategyRequest strategy, TradingRules rules, MarketSession market,
			Instant now) {
		List<StrategyLeg> unpriced = strategy.legs().stream().filter(leg -> leg.quote() == null).toList();
		if (!unpriced.isEmpty()) {
			checks.add(Check.fail(CheckCode.PRICE_AVAILABLE, "No price yet for " + names(unpriced) + "."));
			return false;
		}
		List<StrategyLeg> old = PriceChecks.closed(market) ? List.of()
				: strategy.legs().stream().filter(leg -> !PriceChecks.isFresh(leg.quote(), rules, now)).toList();
		checks.add(old.isEmpty()
				? Check.pass(CheckCode.PRICE_FRESH, PriceChecks.closed(market)
						? "Every leg is judged on its last price before the market closed." : "Every leg has a live price.")
				: Check.fail(CheckCode.PRICE_FRESH, "Live prices stopped for " + names(old) + ". Your rules allow no order on a"
						+ " price older than " + rules.stalePriceSeconds() + " s."));
		return strategy.legs().stream().allMatch(leg -> leg.price() != null);
	}

	private static String names(List<StrategyLeg> legs) {
		return legs.stream().map(leg -> leg.instrument().substring(leg.instrument().indexOf(':') + 1))
				.collect(Collectors.joining(", "));
	}

	/** Each leg is on the broker's list, in whole lots, and goes out as one order. */
	private static void legs(List<Check> checks, StrategyRequest strategy) {
		int before = checks.size();
		for (StrategyLeg leg : strategy.legs()) {
			switch (leg.listing()) {
				case Listing.NotListed n -> checks.add(Check.fail(CheckCode.LISTED, n.reason()));
				case Listing.Unavailable u -> checks.add(Check.fail(CheckCode.LISTED, u.reason()));
				case Listing.Listed _ -> { }
				case null -> { }
			}
			if (leg.quantity() < 1 || leg.quantity() % leg.lot() != 0) {
				checks.add(Check.fail(CheckCode.QUANTITY, leg.instrument() + ": " + leg.quantity()
						+ " is not a whole number of lots of " + leg.lot() + "."));
			}
			Contract contract = leg.contract();
			if (contract.freezeQuantity() != null && leg.quantity() > contract.freezeQuantity()) {
				checks.add(Check.fail(CheckCode.FREEZE_QUANTITY, leg.instrument() + ": " + leg.quantity()
						+ " is above the freeze limit of " + contract.freezeQuantity() + " for " + contract.freezeOf()
						+ ", so it could not go out as one order."));
			}
			if (contract.problem() != null) {
				checks.add(Check.fail(CheckCode.MULTIPLIER, contract.problem()));
			}
		}
		if (checks.size() == before) {
			int count = strategy.legs().size();
			checks.add(Check.pass(CheckCode.QUANTITY, (count == 1 ? "The leg is" : "All " + count + " legs are")
					+ " in whole lots and within the freeze limit."));
		}
	}

	private static Check cover(StrategyRisk risk, TradingRules rules) {
		if (risk.defined()) {
			return Check.pass(CheckCode.OPTION_COVER, "Defined risk: at most " + money(risk.maxLoss())
					+ " can be lost at expiry.");
		}
		return rules.undefinedRiskAllowed()
				? Check.pass(CheckCode.OPTION_COVER, "Undefined risk: an option sold is not covered by one bought. Your rules"
						+ " allow it.")
				: Check.fail(CheckCode.OPTION_COVER, "Undefined risk: an option sold is not covered by one bought, and your"
						+ " rules do not allow that. Buy an option of the same type to cover it.");
	}

	private static Check shape(BigDecimal atRisk) {
		return atRisk != null
				? Check.pass(CheckCode.PLAN_SHAPE, "The strategy risks " + money(atRisk) + ".")
				: Check.fail(CheckCode.PLAN_SHAPE, "A strategy whose loss is not limited needs a stop-loss.");
	}
}
