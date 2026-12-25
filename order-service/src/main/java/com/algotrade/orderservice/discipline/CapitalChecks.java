package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.money;
import static com.algotrade.orderservice.discipline.Amounts.plain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import com.algotrade.orderservice.broker.model.Variety;

/**
 * {@link Layer#CAPITAL}: the plan's size (asked for, or the most every limit allows, in whole lots and
 * within the freeze limit), its risk and value against the budgets, what it needs from the free funds
 * (the broker's margin for it, see {@link Margin}), and the number of open positions.
 */
final class CapitalChecks {

	/** The plan's size, what it risks and what it sets aside (0 and zeros when it has no shape). */
	record Sized(int quantity, BigDecimal risk, BigDecimal blocked) {}

	private CapitalChecks() {}

	/**
	 * @param shaped whether the plan has its shape: without it nothing is sized
	 * @param lot    the broker's lot size (1: none)
	 */
	static Sized add(List<Check> checks, PlanRequest plan, TradingRules rules, AccountState state, BigDecimal entry,
			boolean shaped, int lot, Contract spec, Margin margin) {
		int quantity = 0;
		BigDecimal risk = BigDecimal.ZERO;
		BigDecimal blocked = BigDecimal.ZERO;
		if (shaped) {
			Budgets budgets = Budgets.of(rules, state);
			BigDecimal units = spec.units();
			BigDecimal perUnit = entry.subtract(plan.stopPrice()).abs();
			BigDecimal marginPerUnit = margin.perUnit(entry.multiply(units));
			quantity = plan.quantity() == null ? sized(checks, budgets, state, perUnit, entry, marginPerUnit, lot, spec)
					: asked(checks, plan.quantity(), lot);
			Integer freeze = spec.freezeQuantity();
			if (freeze != null && quantity >= 1) {
				checks.add(quantity <= freeze
						? Check.pass(CheckCode.FREEZE_QUANTITY, "Quantity " + quantity + " is within the freeze limit of "
								+ freeze + " for " + spec.freezeOf() + ": every order of the plan goes out whole.")
						: Check.fail(CheckCode.FREEZE_QUANTITY, "Quantity " + quantity + " is above the freeze limit of "
								+ freeze + " for " + spec.freezeOf() + ": its stop or exit could not go out as one order."
								+ " Use " + (freeze / lot * lot) + " or fewer."));
			}
			Integer legs = plan.choices().variety() == Variety.ICEBERG ? plan.choices().icebergLegs() : null;
			if (legs != null && quantity >= 1) {
				int lots = quantity / lot; // lots, or shares when the lot is 1
				checks.add(lots >= legs
						? Check.pass(CheckCode.ICEBERG_LEGS, "Iceberg of " + legs + " legs, "
								+ (lot == 1 ? "at least 1 share" : "at least 1 lot") + " each.")
						: Check.fail(CheckCode.ICEBERG_LEGS, "An iceberg in " + legs + " legs needs at least "
								+ legs + (lot == 1 ? " shares" : " lots") + "; this plan has " + lots + "."));
			}
			risk = perUnit.multiply(BigDecimal.valueOf(quantity)).multiply(units);
			BigDecimal value = entry.multiply(BigDecimal.valueOf(quantity)).multiply(units).setScale(2, RoundingMode.HALF_UP);

			checks.add(risk.compareTo(budgets.riskPerTrade()) <= 0
					? Check.pass(CheckCode.RISK_PER_TRADE, "Risk " + money(risk) + " is within "
							+ plain(rules.riskPerTradePercent()) + "% of deployable capital (" + money(budgets.riskPerTrade()) + ").")
					: Check.fail(CheckCode.RISK_PER_TRADE, "Risk " + money(risk) + " is more than "
							+ plain(rules.riskPerTradePercent()) + "% of deployable capital (" + money(budgets.riskPerTrade()) + ")."));
			checks.add(value.compareTo(budgets.positionCap()) <= 0
					? Check.pass(CheckCode.POSITION_SIZE, "Position " + money(value) + " is within "
							+ plain(rules.maxPositionPercent()) + "% of deployable capital (" + money(budgets.positionCap()) + ").")
					: Check.fail(CheckCode.POSITION_SIZE, "Position " + money(value) + " is more than "
							+ plain(rules.maxPositionPercent()) + "% of deployable capital (" + money(budgets.positionCap()) + ")."));
			blocked = margin.perUnit() == null ? value
					: margin.perUnit().multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
			checks.add(funds(margin, blocked, state.cash()));
			checks.add(lossBudget(CheckCode.DAILY_LOSS, "today's", risk, budgets.dailyRemaining(), budgets.dailyLimit()));
			checks.add(lossBudget(CheckCode.WEEKLY_LOSS, "this week's", risk, budgets.weeklyRemaining(),
					budgets.weeklyLimit()));
		}
		checks.add(state.openPositions() < rules.maxOpenPositions()
				? Check.pass(CheckCode.OPEN_POSITIONS,
						state.openPositions() + " of " + rules.maxOpenPositions() + " positions open.")
				: Check.fail(CheckCode.OPEN_POSITIONS,
						"Already " + state.openPositions() + " positions open; at most " + rules.maxOpenPositions() + "."));
		return new Sized(quantity, risk, blocked);
	}

	/**
	 * What the entry needs against the free funds: the broker's margin for it, or its full value when that is
	 * all that is known (and said so); nothing when even that would understate it.
	 */
	private static Check funds(Margin margin, BigDecimal needed, BigDecimal cash) {
		if (!margin.known()) {
			return Check.fail(CheckCode.FUNDS, margin.note());
		}
		boolean covered = needed.compareTo(cash) <= 0;
		if (margin.perUnit() != null) {
			String whose = margin.note() == null ? "the broker's margin" : margin.note();
			return covered
					? Check.pass(CheckCode.FUNDS, "Free funds " + money(cash) + " cover the margin of " + money(needed)
							+ " (" + whose + ").")
					: Check.fail(CheckCode.FUNDS, "Needs a margin of " + money(needed) + " (" + whose + "); free funds are "
							+ money(cash) + ".");
		}
		String why = margin.note() == null ? "" : " Counted at the full value: " + margin.note();
		return covered
				? Check.pass(CheckCode.FUNDS, "Free funds " + money(cash) + " cover " + money(needed) + "." + why)
				: Check.fail(CheckCode.FUNDS, "Needs " + money(needed) + "; free funds are " + money(cash) + "." + why);
	}

	/** No quantity asked for: the most every limit allows, in whole lots, stopping at the freeze limit. */
	private static int sized(List<Check> checks, Budgets budgets, AccountState state, BigDecimal perUnit,
			BigDecimal entry, BigDecimal marginPerUnit, int lot, Contract spec) {
		BigDecimal units = spec.units();
		Integer freeze = spec.freezeQuantity();
		Map.Entry<String, Long> tightest = budgets.tightest(perUnit.multiply(units), entry.multiply(units), marginPerUnit,
				state.cash());
		long fits = Math.max(0, Math.min(Integer.MAX_VALUE, tightest.getValue()));
		String limit = tightest.getKey();
		if (freeze != null && fits > freeze) {
			fits = freeze;
			limit = "the freeze limit of " + freeze + " for " + spec.freezeOf();
		}
		int quantity = (int) (fits / lot * lot); // whole lots only
		if (lot == 1) {
			checks.add(quantity >= 1
					? Check.pass(CheckCode.QUANTITY,
							"Sized to " + quantity + ": the most every limit allows (tightest: " + limit + ").")
					: Check.fail(CheckCode.QUANTITY,
							"Not even 1 fits: " + limit + " allows none at this stop distance."));
		} else {
			checks.add(quantity >= lot
					? Check.pass(CheckCode.QUANTITY, "Sized to " + quantity + " (" + quantity / lot
							+ " lots of " + lot + "): the most every limit allows (tightest: " + limit + ").")
					: Check.fail(CheckCode.QUANTITY, "Not even 1 lot of " + lot + " fits: "
							+ limit + " allows " + fits + " at this stop distance."));
		}
		return quantity;
	}

	/** The quantity asked for: at least 1, in whole lots (0 when below 1). */
	private static int asked(List<Check> checks, int asked, int lot) {
		if (asked < 1) {
			checks.add(Check.fail(CheckCode.QUANTITY, "Quantity must be at least 1."));
			return 0;
		}
		if (asked % lot == 0) {
			checks.add(Check.pass(CheckCode.QUANTITY, lot == 1 ? "Quantity " + asked + " as planned."
					: "Quantity " + asked + " (" + asked / lot + " lots of " + lot + ") as planned."));
		} else {
			int below = asked / lot * lot;
			checks.add(Check.fail(CheckCode.QUANTITY, "Quantity " + asked + " is not a whole number of lots of "
					+ lot + ": use " + (below > 0 ? below + " or " : "") + (below + lot) + "."));
		}
		return asked;
	}

	private static Check lossBudget(CheckCode code, String period, BigDecimal risk, BigDecimal remaining,
			BigDecimal limit) {
		if (remaining.signum() <= 0) {
			return Check.fail(code, "Trading is stopped: " + period + " loss limit (" + money(limit)
					+ ") is used up by losses and open risk.");
		}
		return risk.compareTo(remaining) <= 0
				? Check.pass(code, "Risk " + money(risk) + " fits in the " + money(remaining) + " left of "
						+ period + " loss limit.")
				: Check.fail(code, "Risk " + money(risk) + " is more than the " + money(remaining)
						+ " left of " + period + " loss limit (" + money(limit) + ").");
	}
}
