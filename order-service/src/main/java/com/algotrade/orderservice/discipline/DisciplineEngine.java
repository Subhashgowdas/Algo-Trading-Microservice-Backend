package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.broker.Variety;

/**
 * "No plan, no order": decides whether a trade plan may be placed, and how big it may be.
 * <p>
 * Pure: the same plan, rules, account state, price and time always give the same decision. Nothing
 * here reads a database or a clock, so every rule is tested directly and a decision can be
 * replayed from what was stored with it. Every check runs and is reported, so a refusal lists
 * everything to fix at once, not just the first problem.
 */
public final class DisciplineEngine {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private DisciplineEngine() {}

	private static final java.time.format.DateTimeFormatter HH_MM = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
			.withZone(java.time.ZoneId.of("Asia/Kolkata"));

	/** An intraday entry only while there is time left before our exit (shown in IST). */
	static Check intradayCheck(Intraday intraday, Instant now) {
		if (intraday == null) {
			return Check.fail("MIS_CUTOFF", Layer.SAFETY, "No square-off time is known for this exchange: use a"
					+ " delivery or carry-forward product.");
		}
		String times = " AlgoTrade closes it at " + HH_MM.format(intraday.exitAt()) + ", before the broker's "
				+ HH_MM.format(intraday.squareOffAt()) + " square-off.";
		return now.isBefore(intraday.entriesUntil())
				? Check.pass("MIS_CUTOFF", Layer.SAFETY, "Intraday entries are open until "
						+ HH_MM.format(intraday.entriesUntil()) + "." + times)
				: Check.fail("MIS_CUTOFF", Layer.SAFETY, "Intraday entries closed at "
						+ HH_MM.format(intraday.entriesUntil()) + "." + times);
	}

	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Instant now) {
		return decide(plan, rules, state, quote, null, now);
	}

	/**
	 * @param listing what the broker's instrument list says about the instrument; null for paper,
	 *                which has no list (then the listing, tick and lot checks are not made)
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Instant now) {
		return decide(plan, rules, state, quote, listing, null, now);
	}

	/**
	 * @param intraday today's times for an intraday (MIS) plan on its exchange; null otherwise, and
	 *                 for an MIS plan on an exchange with no square-off time known (then it fails)
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Intraday intraday, Instant now) {
		return decide(plan, rules, state, quote, listing, intraday, Contract.PLAIN, now);
	}

	/**
	 * @param contract the contract's multiplier and freeze limit at the broker ({@link Contract#PLAIN}: units of
	 *                 1, no limit kept). Risk, value and funds count price x quantity x multiplier; a quantity
	 *                 above the freeze limit is refused and sizing stops at it, so every stop, target and exit
	 *                 can go out as one order.
	 */
	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Listing listing, Intraday intraday, Contract contract, Instant now) {
		List<Check> checks = new ArrayList<>();
		Contract spec = contract == null ? Contract.PLAIN : contract;
		BigDecimal units = spec.units();
		Integer freeze = spec.freezeQuantity();

		// ---- SAFETY: the kill switch, and a price we can trust
		checks.add(state.killSwitch() == null
				? Check.pass("KILL_SWITCH", Layer.SAFETY, "Kill switch is off.")
				: Check.fail("KILL_SWITCH", Layer.SAFETY, "Kill switch is on: " + state.killSwitch()));
		if (plan.choices().product() == Product.MIS) {
			checks.add(intradayCheck(intraday, now));
		}
		BigDecimal last = quote == null ? null : quote.lastPrice();
		if (quote == null) {
			checks.add(Check.fail("PRICE_AVAILABLE", Layer.SAFETY, "No price for " + plan.instrument() + " yet."));
		} else {
			long age = Math.max(0, Duration.between(quote.at(), now).toSeconds());
			checks.add(age <= rules.stalePriceSeconds()
					? Check.pass("PRICE_FRESH", Layer.SAFETY, "Price " + money(last) + " is " + age + "s old.")
					: Check.fail("PRICE_FRESH", Layer.SAFETY, "The latest price is " + age + "s old; at most "
							+ rules.stalePriceSeconds() + "s is allowed."));
		}
		BigDecimal entry = plan.entryType() == EntryType.LIMIT ? plan.entryPrice() : last;
		boolean gtt = plan.choices().variety() == Variety.GTT;
		if (gtt) {
			checks.add(Check.pass("PRICE_BAND", Layer.SAFETY, "A GTT entry waits for its price: it may be far from the"
					+ " last price."));
		} else if (plan.entryType() == EntryType.LIMIT && last != null && positive(entry)) {
			BigDecimal away = entry.subtract(last).abs().multiply(HUNDRED).divide(last, 2, RoundingMode.HALF_UP);
			checks.add(away.compareTo(rules.priceBandPercent()) <= 0
					? Check.pass("PRICE_BAND", Layer.SAFETY, "Limit price is " + away + "% from the last price.")
					: Check.fail("PRICE_BAND", Layer.SAFETY, "Limit price is " + away + "% from the last price "
							+ money(last) + "; at most " + plain(rules.priceBandPercent()) + "% is allowed."));
		}

		// ---- INSTRUMENT: the plan's prices make sense together
		String shapeProblem = shapeProblem(plan, entry);
		boolean shaped = shapeProblem == null;
		checks.add(shaped
				? Check.pass("PLAN_SHAPE", Layer.INSTRUMENT, plan.side() == Side.LONG
						? "Stop below and target above the entry."
						: "Stop above and target below the entry.")
				: Check.fail("PLAN_SHAPE", Layer.INSTRUMENT, shapeProblem));
		Listing.Listed listed = listing instanceof Listing.Listed l ? l : null;
		if (listing != null) {
			checks.add(switch (listing) {
				case Listing.Listed l -> Check.pass("LISTED", Layer.INSTRUMENT, plan.instrument() + " is on " + l.broker()
						+ "'s list: tick " + plain(l.tickSize()) + ", lot " + l.lotSize() + ".");
				case Listing.NotListed n -> Check.fail("LISTED", Layer.INSTRUMENT, n.reason());
				case Listing.Unavailable u -> Check.fail("LISTED", Layer.INSTRUMENT, u.reason());
			});
		}
		if (listed != null) {
			checks.add(tickCheck(plan, listed.tickSize()));
		}
		int lot = listed == null ? 1 : listed.lotSize();
		if (spec.problem() != null) {
			checks.add(Check.fail("MULTIPLIER", Layer.INSTRUMENT, spec.problem()));
		} else if (units.compareTo(BigDecimal.ONE) != 0) {
			checks.add(Check.pass("MULTIPLIER", Layer.INSTRUMENT, "One quantity is " + plain(units)
					+ " units: risk, value and P&L count them."));
		}

		// ---- CAPITAL: size, funds, loss budgets
		Budgets budgets = Budgets.of(rules, state);
		int quantity = 0;
		BigDecimal risk = BigDecimal.ZERO;
		if (shaped) {
			BigDecimal perUnit = entry.subtract(plan.stopPrice()).abs();
			if (plan.quantity() == null) {
				Map.Entry<String, Long> tightest = tightest(budgets, perUnit.multiply(units), entry.multiply(units),
						state.cash());
				long fits = Math.max(0, Math.min(Integer.MAX_VALUE, tightest.getValue()));
				String limit = tightest.getKey();
				if (freeze != null && fits > freeze) {
					fits = freeze;
					limit = "the freeze limit of " + freeze + " for " + spec.freezeOf();
				}
				quantity = (int) (fits / lot * lot); // whole lots only
				if (lot == 1) {
					checks.add(quantity >= 1
							? Check.pass("QUANTITY", Layer.CAPITAL,
									"Sized to " + quantity + ": the most every limit allows (tightest: " + limit + ").")
							: Check.fail("QUANTITY", Layer.CAPITAL,
									"Not even 1 fits: " + limit + " allows none at this stop distance."));
				} else {
					checks.add(quantity >= lot
							? Check.pass("QUANTITY", Layer.CAPITAL, "Sized to " + quantity + " (" + quantity / lot
									+ " lots of " + lot + "): the most every limit allows (tightest: " + limit + ").")
							: Check.fail("QUANTITY", Layer.CAPITAL, "Not even 1 lot of " + lot + " fits: "
									+ limit + " allows " + fits + " at this stop distance."));
				}
			} else if (plan.quantity() < 1) {
				checks.add(Check.fail("QUANTITY", Layer.CAPITAL, "Quantity must be at least 1."));
			} else {
				quantity = plan.quantity();
				if (quantity % lot == 0) {
					checks.add(Check.pass("QUANTITY", Layer.CAPITAL, lot == 1 ? "Quantity " + quantity + " as planned."
							: "Quantity " + quantity + " (" + quantity / lot + " lots of " + lot + ") as planned."));
				} else {
					int below = quantity / lot * lot;
					checks.add(Check.fail("QUANTITY", Layer.CAPITAL, "Quantity " + quantity + " is not a whole number of lots of "
							+ lot + ": use " + (below > 0 ? below + " or " : "") + (below + lot) + "."));
				}
			}
			if (freeze != null && quantity >= 1) {
				checks.add(quantity <= freeze
						? Check.pass("FREEZE_QUANTITY", Layer.CAPITAL, "Quantity " + quantity + " is within the freeze limit of "
								+ freeze + " for " + spec.freezeOf() + ": every order of the plan goes out whole.")
						: Check.fail("FREEZE_QUANTITY", Layer.CAPITAL, "Quantity " + quantity + " is above the freeze limit of "
								+ freeze + " for " + spec.freezeOf() + ": its stop or exit could not go out as one order."
								+ " Use " + (freeze / lot * lot) + " or fewer."));
			}
			Integer legs = plan.choices().variety() == Variety.ICEBERG ? plan.choices().icebergLegs() : null;
			if (legs != null && quantity >= 1) {
				int lots = quantity / lot; // lots, or shares when the lot is 1
				checks.add(lots >= legs
						? Check.pass("ICEBERG_LEGS", Layer.CAPITAL, "Iceberg of " + legs + " legs, "
								+ (lot == 1 ? "at least 1 share" : "at least 1 lot") + " each.")
						: Check.fail("ICEBERG_LEGS", Layer.CAPITAL, "An iceberg in " + legs + " legs needs at least "
								+ legs + (lot == 1 ? " shares" : " lots") + "; this plan has " + lots + "."));
			}
			risk = perUnit.multiply(BigDecimal.valueOf(quantity)).multiply(units);
			BigDecimal value = entry.multiply(BigDecimal.valueOf(quantity)).multiply(units).setScale(2, RoundingMode.HALF_UP);

			checks.add(risk.compareTo(budgets.riskPerTrade) <= 0
					? Check.pass("RISK_PER_TRADE", Layer.CAPITAL, "Risk " + money(risk) + " is within "
							+ plain(rules.riskPerTradePercent()) + "% of deployable capital (" + money(budgets.riskPerTrade) + ").")
					: Check.fail("RISK_PER_TRADE", Layer.CAPITAL, "Risk " + money(risk) + " is more than "
							+ plain(rules.riskPerTradePercent()) + "% of deployable capital (" + money(budgets.riskPerTrade) + ")."));
			checks.add(value.compareTo(budgets.positionCap) <= 0
					? Check.pass("POSITION_SIZE", Layer.CAPITAL, "Position " + money(value) + " is within "
							+ plain(rules.maxPositionPercent()) + "% of deployable capital (" + money(budgets.positionCap) + ").")
					: Check.fail("POSITION_SIZE", Layer.CAPITAL, "Position " + money(value) + " is more than "
							+ plain(rules.maxPositionPercent()) + "% of deployable capital (" + money(budgets.positionCap) + ")."));
			checks.add(value.compareTo(state.cash()) <= 0
					? Check.pass("FUNDS", Layer.CAPITAL, "Free funds " + money(state.cash()) + " cover " + money(value) + ".")
					: Check.fail("FUNDS", Layer.CAPITAL, "Needs " + money(value) + "; free funds are " + money(state.cash()) + "."));
			checks.add(lossBudgetCheck("DAILY_LOSS", "today's", risk, budgets.dailyRemaining, budgets.dailyLimit));
			checks.add(lossBudgetCheck("WEEKLY_LOSS", "this week's", risk, budgets.weeklyRemaining, budgets.weeklyLimit));
		}
		checks.add(state.openPositions() < rules.maxOpenPositions()
				? Check.pass("OPEN_POSITIONS", Layer.CAPITAL,
						state.openPositions() + " of " + rules.maxOpenPositions() + " positions open.")
				: Check.fail("OPEN_POSITIONS", Layer.CAPITAL,
						"Already " + state.openPositions() + " positions open; at most " + rules.maxOpenPositions() + "."));

		// ---- PLAN: worth the risk
		if (shaped) {
			BigDecimal rewardToRisk = plan.targetPrice().subtract(entry).abs()
					.divide(entry.subtract(plan.stopPrice()).abs(), 2, RoundingMode.HALF_UP);
			checks.add(rewardToRisk.compareTo(rules.minRewardToRisk()) >= 0
					? Check.pass("REWARD_TO_RISK", Layer.PLAN, "Reward is " + rewardToRisk + "× the risk.")
					: Check.fail("REWARD_TO_RISK", Layer.PLAN, "Reward is only " + rewardToRisk + "× the risk; at least "
							+ plain(rules.minRewardToRisk()) + "× is required."));
		}

		// ---- BEHAVIOUR: habits that lose money
		checks.add(state.entriesToday() < rules.maxEntriesPerDay()
				? Check.pass("ENTRIES_PER_DAY", Layer.BEHAVIOUR,
						state.entriesToday() + " of " + rules.maxEntriesPerDay() + " entries used today.")
				: Check.fail("ENTRIES_PER_DAY", Layer.BEHAVIOUR,
						"All " + rules.maxEntriesPerDay() + " entries for today are used."));
		checks.add(state.lossStreakToday() < rules.consecutiveLossesStop()
				? Check.pass("LOSS_STREAK", Layer.BEHAVIOUR, state.lossStreakToday() + " losing trades in a row today.")
				: Check.fail("LOSS_STREAK", Layer.BEHAVIOUR, state.lossStreakToday()
						+ " losing trades in a row: trading is stopped for today."));
		checks.add(waitCheck("LOSS_COOLDOWN", state.lastLossAt(), rules.cooldownAfterLossMinutes(), now,
				"No recent loss.", "Pause after a loss"));
		checks.add(waitCheck("REENTRY_WAIT", state.lastExitOfInstrument(), rules.reentryMinutes(), now,
				"No recent position in " + plan.instrument() + ".", "Wait before re-entering " + plan.instrument()));

		boolean approved = checks.stream().allMatch(Check::passed);
		return new Decision(approved, quantity, entry, risk.setScale(2, RoundingMode.HALF_UP), List.copyOf(checks), units);
	}

	/**
	 * Whether a plan may take new prices. A change may lower the risk or the money set aside, never
	 * raise them: what was approved stays the most that can be lost. While the entry waits, the plan
	 * must still have its shape and its reward to risk; once open, the stop only tightens, and stop
	 * and target must stay on their side of the last price (else they would fill at once: use exit).
	 *
	 * @param listing the broker's list (tick); null for paper
	 */
	public static List<Check> reviewChange(PlanChange c, TradingRules rules, Quote quote, Listing listing, Instant now) {
		List<Check> checks = new ArrayList<>();
		boolean pendingLimit = !c.open() && c.entryType() == EntryType.LIMIT;
		boolean needsPrice = !pendingLimit || c.entryChanged();
		BigDecimal last = quote == null ? null : quote.lastPrice();
		if (needsPrice) {
			if (quote == null) {
				checks.add(Check.fail("PRICE_AVAILABLE", Layer.SAFETY, "No price for the instrument yet."));
			} else {
				long age = Math.max(0, Duration.between(quote.at(), now).toSeconds());
				checks.add(age <= rules.stalePriceSeconds()
						? Check.pass("PRICE_FRESH", Layer.SAFETY, "Price " + money(last) + " is " + age + "s old.")
						: Check.fail("PRICE_FRESH", Layer.SAFETY, "The latest price is " + age + "s old; at most "
								+ rules.stalePriceSeconds() + "s is allowed."));
			}
		}
		boolean isLong = c.side() == Side.LONG;
		BigDecimal stop = c.stopAfter();
		BigDecimal target = c.targetAfter();
		// The price the stop and target are judged from: the limit (waiting), else the last price.
		BigDecimal basis = pendingLimit ? c.entryAfter() : last;
		if (basis != null) {
			boolean shaped = isLong ? stop.compareTo(basis) < 0 && target.compareTo(basis) > 0
					: stop.compareTo(basis) > 0 && target.compareTo(basis) < 0;
			String from = pendingLimit ? "the entry " + plain(basis) : "the last price " + plain(basis);
			checks.add(shaped
					? Check.pass("CHANGE_SHAPE", Layer.INSTRUMENT, (isLong ? "Stop below and target above " : "Stop above and target below ") + from + ".")
					: Check.fail("CHANGE_SHAPE", Layer.INSTRUMENT, (isLong ? "The stop must stay below and the target above "
							: "The stop must stay above and the target below ") + from
							+ (c.open() ? "; to close now, exit instead." : ".")));
		}
		if (pendingLimit && c.entryChanged() && last != null && !c.gttEntry()) {
			BigDecimal away = c.newEntry().subtract(last).abs().multiply(HUNDRED).divide(last, 2, RoundingMode.HALF_UP);
			checks.add(away.compareTo(rules.priceBandPercent()) <= 0
					? Check.pass("PRICE_BAND", Layer.SAFETY, "Limit price is " + away + "% from the last price.")
					: Check.fail("PRICE_BAND", Layer.SAFETY, "Limit price is " + away + "% from the last price "
							+ money(last) + "; at most " + plain(rules.priceBandPercent()) + "% is allowed."));
		}
		if (listing instanceof Listing.Listed listed) {
			List<String> off = new ArrayList<>();
			if (c.entryChanged() && !onTick(c.newEntry(), listed.tickSize())) {
				off.add("entry " + plain(c.newEntry()));
			}
			if (c.stopChanged() && !onTick(c.newStop(), listed.tickSize())) {
				off.add("stop " + plain(c.newStop()));
			}
			if (c.targetChanged() && !onTick(c.newTarget(), listed.tickSize())) {
				off.add("target " + plain(c.newTarget()));
			}
			checks.add(off.isEmpty()
					? Check.pass("TICK_SIZE", Layer.INSTRUMENT, "Prices are on the tick of " + plain(listed.tickSize()) + ".")
					: Check.fail("TICK_SIZE", Layer.INSTRUMENT, "Not on the tick of " + plain(listed.tickSize()) + ": "
							+ String.join(", ", off) + "."));
		}
		if (c.open()) {
			if (c.stopChanged()) {
				boolean tighter = isLong ? c.newStop().compareTo(c.stopPrice()) > 0 : c.newStop().compareTo(c.stopPrice()) < 0;
				checks.add(tighter
						? Check.pass("STOP_TIGHTER", Layer.CAPITAL, "The stop moves from " + plain(c.stopPrice()) + " to "
								+ plain(c.newStop()) + ": less at risk.")
						: Check.fail("STOP_TIGHTER", Layer.CAPITAL, "A stop only moves toward the price once the position is"
								+ " open (" + (isLong ? "up" : "down") + " from " + plain(c.stopPrice()) + "): widening it adds risk."));
			}
		} else if (basis != null) {
			BigDecimal perUnit = basis.subtract(stop).abs();
			BigDecimal risk = perUnit.multiply(BigDecimal.valueOf(c.quantity())).multiply(c.multiplier())
					.setScale(2, RoundingMode.HALF_UP);
			checks.add(risk.compareTo(c.approvedRisk()) <= 0
					? Check.pass("RISK_NOT_RAISED", Layer.CAPITAL, "Risk " + money(risk) + " is within the approved "
							+ money(c.approvedRisk()) + ".")
					: Check.fail("RISK_NOT_RAISED", Layer.CAPITAL, "Risk would be " + money(risk) + ", more than the approved "
							+ money(c.approvedRisk()) + ": cancel and plan again to take more risk."));
			if (pendingLimit && c.entryChanged()) {
				BigDecimal value = c.newEntry().multiply(BigDecimal.valueOf(c.quantity())).multiply(c.multiplier())
						.setScale(2, RoundingMode.HALF_UP);
				checks.add(value.compareTo(c.blocked()) <= 0
						? Check.pass("POSITION_NOT_RAISED", Layer.CAPITAL, "Position " + money(value) + " is within the "
								+ money(c.blocked()) + " set aside.")
						: Check.fail("POSITION_NOT_RAISED", Layer.CAPITAL, "Position would be " + money(value) + ", more than the "
								+ money(c.blocked()) + " set aside: cancel and plan again to pay more."));
			}
			if (perUnit.signum() > 0) {
				BigDecimal rewardToRisk = target.subtract(basis).abs().divide(perUnit, 2, RoundingMode.HALF_UP);
				checks.add(rewardToRisk.compareTo(rules.minRewardToRisk()) >= 0
						? Check.pass("REWARD_TO_RISK", Layer.PLAN, "Reward is " + rewardToRisk + "× the risk.")
						: Check.fail("REWARD_TO_RISK", Layer.PLAN, "Reward is only " + rewardToRisk + "× the risk; at least "
								+ plain(rules.minRewardToRisk()) + "× is required."));
			}
		}
		return List.copyOf(checks);
	}

	/** Entry (a limit), stop and target must be multiples of the tick, or the broker refuses the order. */
	private static Check tickCheck(PlanRequest plan, BigDecimal tick) {
		List<String> off = new ArrayList<>();
		if (plan.entryType() == EntryType.LIMIT && !onTick(plan.entryPrice(), tick)) {
			off.add("entry " + plain(plan.entryPrice()));
		}
		if (!onTick(plan.stopPrice(), tick)) {
			off.add("stop " + plain(plan.stopPrice()));
		}
		if (!onTick(plan.targetPrice(), tick)) {
			off.add("target " + plain(plan.targetPrice()));
		}
		return off.isEmpty()
				? Check.pass("TICK_SIZE", Layer.INSTRUMENT, "Prices are on the tick of " + plain(tick) + ".")
				: Check.fail("TICK_SIZE", Layer.INSTRUMENT, "Not on the tick of " + plain(tick) + ": " + String.join(", ", off)
						+ ". Use a multiple of " + plain(tick) + ".");
	}

	private static boolean onTick(BigDecimal price, BigDecimal tick) {
		return price == null || price.signum() <= 0 || price.remainder(tick).signum() == 0;
	}

	/** Where the trader stands against today's limits, for the trading screen. */
	public static DisciplineStatus status(TradingRules rules, AccountState state, Instant now) {
		Budgets budgets = Budgets.of(rules, state);
		List<String> halted = new ArrayList<>();
		if (state.killSwitch() != null) {
			halted.add("Kill switch is on: " + state.killSwitch());
		}
		if (budgets.dailyRemaining.signum() <= 0) {
			halted.add("Today's loss limit is used up.");
		}
		if (budgets.weeklyRemaining.signum() <= 0) {
			halted.add("This week's loss limit is used up.");
		}
		if (state.lossStreakToday() >= rules.consecutiveLossesStop()) {
			halted.add(state.lossStreakToday() + " losing trades in a row today.");
		}
		if (state.entriesToday() >= rules.maxEntriesPerDay()) {
			halted.add("All entries for today are used.");
		}
		Instant cooldownUntil = state.lastLossAt() == null ? null
				: state.lastLossAt().plus(Duration.ofMinutes(rules.cooldownAfterLossMinutes()));
		if (cooldownUntil != null && !now.isBefore(cooldownUntil)) {
			cooldownUntil = null;
		}
		return new DisciplineStatus(budgets.deployable, budgets.riskPerTrade, budgets.dailyLimit,
				budgets.dailyRemaining.max(BigDecimal.ZERO), budgets.weeklyLimit, budgets.weeklyRemaining.max(BigDecimal.ZERO),
				state.openPositions(), rules.maxOpenPositions(), state.entriesToday(), rules.maxEntriesPerDay(),
				state.lossStreakToday(), rules.consecutiveLossesStop(), cooldownUntil, List.copyOf(halted));
	}

	// ---------------------------------------------------------------- helpers

	/** Money limits derived from the rules: all percentages are of deployable capital. */
	private record Budgets(BigDecimal deployable, BigDecimal riskPerTrade, BigDecimal positionCap,
			BigDecimal dailyLimit, BigDecimal dailyRemaining, BigDecimal weeklyLimit, BigDecimal weeklyRemaining) {

		static Budgets of(TradingRules rules, AccountState state) {
			BigDecimal deployable = percentOf(state.capital(), rules.deployablePercent());
			BigDecimal dailyLimit = percentOf(deployable, rules.dailyLossPercent());
			BigDecimal weeklyLimit = percentOf(deployable, rules.weeklyLossPercent());
			// Losses already taken and what the open positions can still lose both use up the budget.
			BigDecimal dailyRemaining = dailyLimit.subtract(loss(state.realizedToday())).subtract(state.openRisk());
			BigDecimal weeklyRemaining = weeklyLimit.subtract(loss(state.realizedThisWeek())).subtract(state.openRisk());
			return new Budgets(deployable, percentOf(deployable, rules.riskPerTradePercent()),
					percentOf(deployable, rules.maxPositionPercent()), dailyLimit, dailyRemaining, weeklyLimit,
					weeklyRemaining);
		}
	}

	/** The limit that allows the fewest units, and how many it allows. */
	private static Map.Entry<String, Long> tightest(Budgets b, BigDecimal perUnit, BigDecimal entry, BigDecimal cash) {
		return List.of(
				Map.entry("risk per trade", units(b.riskPerTrade, perUnit)),
				Map.entry("today's loss limit", units(b.dailyRemaining, perUnit)),
				Map.entry("this week's loss limit", units(b.weeklyRemaining, perUnit)),
				Map.entry("largest position", units(b.positionCap, entry)),
				Map.entry("free funds", units(cash, entry)))
				.stream().min(Comparator.comparingLong(Map.Entry::getValue)).orElseThrow();
	}

	private static long units(BigDecimal budget, BigDecimal perUnit) {
		return budget.signum() <= 0 ? 0 : budget.divide(perUnit, 0, RoundingMode.FLOOR).longValueExact();
	}

	private static Check lossBudgetCheck(String code, String period, BigDecimal risk, BigDecimal remaining,
			BigDecimal limit) {
		if (remaining.signum() <= 0) {
			return Check.fail(code, Layer.CAPITAL, "Trading is stopped: " + period + " loss limit (" + money(limit)
					+ ") is used up by losses and open risk.");
		}
		return risk.compareTo(remaining) <= 0
				? Check.pass(code, Layer.CAPITAL, "Risk " + money(risk) + " fits in the " + money(remaining) + " left of "
						+ period + " loss limit.")
				: Check.fail(code, Layer.CAPITAL, "Risk " + money(risk) + " is more than the " + money(remaining)
						+ " left of " + period + " loss limit (" + money(limit) + ").");
	}

	private static Check waitCheck(String code, Instant since, int minutes, Instant now, String none, String what) {
		if (since == null) {
			return Check.pass(code, Layer.BEHAVIOUR, none);
		}
		Instant until = since.plus(Duration.ofMinutes(minutes));
		if (!now.isBefore(until)) {
			return Check.pass(code, Layer.BEHAVIOUR, what + ": " + minutes + " min has passed.");
		}
		long left = Math.max(1, Duration.between(now, until).toMinutes() + 1);
		return Check.fail(code, Layer.BEHAVIOUR, what + ": " + left + " more min (" + minutes + " min in all).");
	}

	private static String shapeProblem(PlanRequest plan, BigDecimal entry) {
		if (!positive(entry)) {
			return plan.entryType() == EntryType.LIMIT ? "A limit entry needs a positive entry price."
					: "A market entry needs a current price.";
		}
		if (!positive(plan.stopPrice()) || !positive(plan.targetPrice())) {
			return "Every plan needs a stop and a target.";
		}
		boolean ok = plan.side() == Side.LONG
				? plan.stopPrice().compareTo(entry) < 0 && plan.targetPrice().compareTo(entry) > 0
				: plan.stopPrice().compareTo(entry) > 0 && plan.targetPrice().compareTo(entry) < 0;
		if (ok) {
			return null;
		}
		return plan.side() == Side.LONG
				? "For a long trade the stop must be below the entry (" + money(entry) + ") and the target above it."
				: "For a short trade the stop must be above the entry (" + money(entry) + ") and the target below it.";
	}

	private static BigDecimal percentOf(BigDecimal amount, BigDecimal percent) {
		return amount.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
	}

	private static BigDecimal loss(BigDecimal pnl) {
		return pnl.signum() < 0 ? pnl.negate() : BigDecimal.ZERO;
	}

	private static boolean positive(BigDecimal value) {
		return value != null && value.signum() > 0;
	}

	static String money(BigDecimal amount) {
		return "₹" + amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
	}

	private static String plain(BigDecimal number) {
		return number.stripTrailingZeros().toPlainString();
	}
}
