package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.money;
import static com.algotrade.orderservice.discipline.Amounts.plain;

import java.math.BigDecimal;
import java.util.List;

/** {@link Layer#CAPITAL}: the premium paid for options in a day, and options sold with nothing bought against them. */
final class OptionChecks {

	private OptionChecks() {}

	/**
	 * @param units the plan's quantity in units of the contract
	 * @param value what the plan is worth at its entry (the premium, for an option bought)
	 */
	static void add(List<Check> checks, PlanRequest plan, TradingRules rules, OptionUse options, Budgets budgets,
			BigDecimal units, BigDecimal value) {
		if (!options.onOption()) {
			return;
		}
		checks.add(plan.side() == Side.LONG ? premium(rules, budgets, value) : cover(rules, options, units));
	}

	static Check premium(TradingRules rules, Budgets budgets, BigDecimal premium) {
		String limit = plain(rules.optionPremiumPercent()) + "% of deployable capital (" + money(budgets.premiumLimit())
				+ ") for options bought in a day";
		return premium.compareTo(budgets.premiumRemaining()) <= 0
				? Check.pass(CheckCode.OPTION_PREMIUM, "Premium " + money(premium) + " fits in the "
						+ money(budgets.premiumRemaining()) + " left of " + limit + ".")
				: Check.fail(CheckCode.OPTION_PREMIUM, "Premium " + money(premium) + " is more than the "
						+ money(budgets.premiumRemaining().max(BigDecimal.ZERO)) + " left of " + limit + ".");
	}

	private static Check cover(TradingRules rules, OptionUse options, BigDecimal units) {
		if (options.cover().compareTo(units) >= 0) {
			return Check.pass(CheckCode.OPTION_COVER, "An option you hold caps the loss of this sale.");
		}
		return rules.undefinedRiskAllowed()
				? Check.pass(CheckCode.OPTION_COVER, "Undefined risk: no bought option caps the loss of this sale. Your"
						+ " rules allow it.")
				: Check.fail(CheckCode.OPTION_COVER, "Undefined risk: no bought option caps the loss of this sale, and your"
						+ " rules do not allow that. Buy an option of the same underlying and type first.");
	}
}
