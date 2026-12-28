package com.algotrade.orderservice.discipline;

import static com.algotrade.orderservice.discipline.Amounts.money;
import static com.algotrade.orderservice.discipline.Amounts.plain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.instruments.Exchange;
import com.algotrade.orderservice.discipline.Decision.Largest;

/**
 * {@link Layer#CAPITAL}: the plan's size (asked for, or the most every limit allows, in whole lots and
 * within the freeze limit), its risk against the budgets, what it sets aside (the broker's margin for it, see
 * {@link Margin}) against the available margin and the limits of one position and one sector, the value of a
 * position in shares against the position size limit, the option rules ({@link OptionChecks}), and the number of
 * open positions.
 * <p>
 * A plan that adds to a position (averaging) is judged as the whole position it makes ({@link HeldPosition}).
 * The value of a future or option contract is not limited: one lot is worth many times what it can lose or
 * needs, so what counts there is its risk at the stop, its margin or premium, and its sector.
 */
final class CapitalChecks {

	/**
	 * The plan's size, what it risks, its contract value, what it sets aside and its largest size (0, zeros and null
	 * without a shape).
	 */
	record Sized(int quantity, BigDecimal risk, BigDecimal contractValue, BigDecimal blocked, Largest largest) {}

	private CapitalChecks() {}

	/**
	 * @param shaped whether the plan has its shape: without it nothing is sized
	 * @param lot    the broker's lot size (1: none)
	 */
	static Sized add(List<Check> checks, PlanRequest plan, TradingRules rules, AccountState state, BigDecimal entry,
			boolean shaped, int lot, Contract spec, Margin margin) {
		int quantity = 0;
		BigDecimal risk = BigDecimal.ZERO;
		BigDecimal contractValue = BigDecimal.ZERO;
		BigDecimal blocked = BigDecimal.ZERO;
		Largest largest = null;
		if (shaped) {
			HeldPosition held = state.heldOn(plan.side());
			Budgets budgets = Budgets.of(rules, state, held);
			boolean shares = shares(plan.instrument(), spec);
			BigDecimal units = spec.units();
			BigDecimal perUnit = entry.subtract(plan.stopPrice()).abs();
			BigDecimal marginPerUnit = margin.perUnit(entry.multiply(units));
			boolean premium = plan.side() == Side.LONG && state.options().onOption();
			Map.Entry<String, Long> tightest = tightest(budgets, perUnit, entry, marginPerUnit, premium, shares, state.sector(), spec);
			largest = largest(tightest, lot);
			quantity = plan.quantity() == null ? sized(checks, largest, tightest.getValue(), lot)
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

			checks.add(riskPerTrade(risk, rules, budgets));
			blocked = margin.perUnit() == null ? value
					: margin.perUnit().multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
			contractValue = spec.contractValue(entry).multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
			checks.add(utilization(premium ? "premium" : "margin", blocked, budgets, rules));
			if (shares) {
				checks.add(positionSize(value, budgets, rules));
			}
			sector(checks, state.sector(), blocked, budgets, rules);
			checks.add(funds(margin, blocked, budgets, rules, state));
			OptionChecks.add(checks, plan, rules, state.options(), budgets, units.multiply(BigDecimal.valueOf(quantity)),
					value);
			checks.add(lossBudget(CheckCode.DAILY_LOSS, "today's", risk, budgets.dailyRemaining(), budgets.dailyLimit()));
			checks.add(lossBudget(CheckCode.WEEKLY_LOSS, "this week's", risk, budgets.weeklyRemaining(),
					budgets.weeklyLimit()));
		}
		checks.add(openPositions(state, rules, adds(plan, state, quantity, entry, spec)));
		return new Sized(quantity, risk, contractValue, blocked, largest);
	}

	static Check riskPerTrade(BigDecimal risk, TradingRules rules, Budgets budgets) {
		return within(CheckCode.RISK_PER_TRADE, "Risk " + money(risk.add(budgets.held().risk())) + together(budgets) + " is",
				" within ", " more than ", risk.add(budgets.held().risk()), budgets.riskPerTrade(), rules.riskPerTradePercent());
	}

	/** Said where the figure counts the position the plan adds to. */
	private static String together(Budgets budgets) {
		return budgets.held().any() ? " with the position you hold" : "";
	}

	/** Whether the instrument is shares: a contract's value is neither what it costs nor what it can lose. */
	private static boolean shares(String instrument, Contract spec) {
		return spec.strike() == null && Exchange.ofInstrument(instrument).map(Exchange::isEquity).orElse(true);
	}

	/** The market exposure in shares, whatever margin is paid for them. */
	static Check positionSize(BigDecimal value, Budgets budgets, TradingRules rules) {
		BigDecimal all = value.add(budgets.held().value());
		return within(CheckCode.POSITION_SIZE, "Position size " + money(all) + together(budgets), all, budgets.positionCap(),
				rules.maxPositionPercent());
	}

	/**
	 * The capital used: what the position sets aside.
	 *
	 * @param what the money it is: margin or premium
	 */
	static Check utilization(String what, BigDecimal blocked, Budgets budgets, TradingRules rules) {
		BigDecimal all = blocked.add(budgets.held().margin());
		return within(CheckCode.CAPITAL_UTILIZATION, "Capital used " + money(all) + " (" + what + ")" + together(budgets), all,
				budgets.utilizationCap(), rules.maxUtilizationPercent());
	}

	/** @param adds what the plan does to the position it adds to; null: it opens one */
	static Check openPositions(AccountState state, TradingRules rules, String adds) {
		int open = state.openPositions();
		int most = rules.maxOpenPositions();
		if (adds != null) {
			return Check.pass(CheckCode.OPEN_POSITIONS, adds + " It stays one position: " + open + " of " + most + " open.");
		}
		return open < most
				? Check.pass(CheckCode.OPEN_POSITIONS, open + " of " + most + " positions open.")
				: Check.fail(CheckCode.OPEN_POSITIONS, open + (open == 1 ? " position is" : " positions are") + " open and your"
						+ " limit is " + most + ". Close one, or raise Maximum open positions in your risk rules. Adding to a"
						+ " position you hold is always possible.");
	}

	/** "Adds to your 10 at an average of ₹1480.00."; null when the plan opens a position. */
	private static String adds(PlanRequest plan, AccountState state, int quantity, BigDecimal entry, Contract spec) {
		HeldPosition held = state.heldOn(plan.side());
		if (!held.any()) {
			return null;
		}
		String to = "Adds to your " + held.quantity() + (plan.side() == Side.LONG ? " bought" : " sold");
		return quantity < 1 || entry == null || entry.signum() <= 0 ? to + "."
				: to + ": the average becomes " + money(held.averageWith(quantity, entry, spec.units())) + ".";
	}

	/**
	 * What the entry needs against the available margin: the broker's margin for it, or its full value when
	 * that is all that is known (and said so); nothing when even that would understate it.
	 */
	static Check funds(Margin margin, BigDecimal needed, Budgets budgets, TradingRules rules,
			AccountState state) {
		if (!margin.known()) {
			return Check.fail(CheckCode.FUNDS, margin.note());
		}
		BigDecimal available = budgets.availableMargin();
		String whose = margin.perUnit() == null ? "" : margin.note() == null ? " (the broker's margin)"
				: " (" + margin.note() + ")";
		String why = margin.perUnit() != null || margin.note() == null ? ""
				: " Counted at the full value: " + margin.note();
		if (needed.compareTo(available) <= 0) {
			return Check.pass(CheckCode.FUNDS, "Required margin " + money(needed) + whose + " is within the available margin of "
					+ money(available) + "." + why);
		}
		String limit = available.compareTo(state.cash()) < 0
				? plain(rules.deployablePercent()) + "% of your capital, less " + money(state.usedMargin()) + " in use"
				: "your free cash";
		return Check.fail(CheckCode.FUNDS, "Required margin " + money(needed) + whose + " is more than the available margin of "
				+ money(available) + " (" + limit + ")." + why);
	}

	/** What the sector's positions use with this one; no check when the exchange gives the instrument no sector. */
	static void sector(List<Check> checks, SectorUse use, BigDecimal blocked, Budgets budgets, TradingRules rules) {
		if (use.sector() != null) {
			checks.add(within(CheckCode.SECTOR, use.sector() + " would use " + money(use.margin().add(blocked)),
					use.margin().add(blocked), budgets.sectorCap(), rules.maxSectorPercent()));
		}
	}

	/** {@code what} (an amount in words) against its share of deployable capital. */
	private static Check within(CheckCode code, String what, BigDecimal amount, BigDecimal cap, BigDecimal percent) {
		return within(code, what, ", within ", ", more than ", amount, cap, percent);
	}

	private static Check within(CheckCode code, String what, String under, String over, BigDecimal amount, BigDecimal cap,
			BigDecimal percent) {
		boolean fits = amount.compareTo(cap) <= 0;
		String text = what + (fits ? under : over) + plain(percent) + "% of deployable capital (" + money(cap) + ").";
		return fits ? Check.pass(code, text) : Check.fail(code, text);
	}

	/**
	 * The most of an instrument the money limits allow, before there is a stop: no risk limit is counted.
	 *
	 * @param entry what one unit of quantity trades at
	 * @param side  a bought option also meets the day's premium limit
	 */
	static Largest affordable(TradingRules rules, AccountState state, String instrument, Side side, BigDecimal entry, int lot, Contract spec,
			Margin margin) {
		if (!margin.known()) {
			return new Largest(0, margin.note());
		}
		return largest(tightest(Budgets.of(rules, state, state.heldOn(side)), BigDecimal.ZERO, entry, margin.perUnit(entry.multiply(spec.units())),
				side == Side.LONG && state.options().onOption(), shares(instrument, spec), state.sector(), spec), lot);
	}

	/** Whole lots only. */
	private static Largest largest(Map.Entry<String, Long> tightest, int lot) {
		return new Largest((int) (tightest.getValue() / lot * lot), tightest.getKey());
	}

	/** The limit that stops the quantity first, the freeze limit included, and the units it allows. */
	private static Map.Entry<String, Long> tightest(Budgets budgets, BigDecimal perUnit, BigDecimal entry,
			BigDecimal marginPerUnit, boolean premium, boolean shares, SectorUse sector, Contract spec) {
		BigDecimal units = spec.units();
		Integer freeze = spec.freezeQuantity();
		Map.Entry<String, Long> tightest = budgets.tightest(perUnit.multiply(units), entry.multiply(units),
				shares, marginPerUnit, premium, sector.sector() != null);
		long fits = Math.max(0, Math.min(Integer.MAX_VALUE, tightest.getValue()));
		return freeze != null && fits > freeze
				? Map.entry("the freeze limit of " + freeze + " for " + spec.freezeOf(), (long) freeze)
				: Map.entry(tightest.getKey(), fits);
	}

	/** No quantity asked for: the most every limit allows, in whole lots. */
	private static int sized(List<Check> checks, Largest largest, long fits, int lot) {
		int quantity = largest.quantity();
		String limit = largest.limit();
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

	static Check lossBudget(CheckCode code, String period, BigDecimal risk, BigDecimal remaining,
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
