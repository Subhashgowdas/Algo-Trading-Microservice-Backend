package com.algotrade.orderservice.discipline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * "No plan, no order": decides whether a trade plan may be placed, and how big it may be.
 * <p>
 * Pure: the same plan, rules, account state, price and time always give the same decision. Nothing
 * here reads a database or a clock, so every rule is tested directly and a decision can be
 * replayed from what was stored with it. Every check runs and is reported, so a refusal lists
 * everything to fix at once, not just the first problem.
 */
public final class DisciplineEngine {

	static final int MIN_REASON_LENGTH = 10;
	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private DisciplineEngine() {}

	public static Decision decide(PlanRequest plan, TradingRules rules, AccountState state, Quote quote,
			Instant now) {
		List<Check> checks = new ArrayList<>();

		// ---- SAFETY: the kill switch, and a price we can trust
		checks.add(state.killSwitch() == null
				? Check.pass("KILL_SWITCH", Layer.SAFETY, "Kill switch is off.")
				: Check.fail("KILL_SWITCH", Layer.SAFETY, "Kill switch is on: " + state.killSwitch()));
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
		if (plan.entryType() == EntryType.LIMIT && last != null && positive(entry)) {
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

		// ---- CAPITAL: size, funds, loss budgets
		Budgets budgets = Budgets.of(rules, state);
		int quantity = 0;
		BigDecimal risk = BigDecimal.ZERO;
		if (shaped) {
			BigDecimal perUnit = entry.subtract(plan.stopPrice()).abs();
			if (plan.quantity() == null) {
				Map.Entry<String, Long> tightest = tightest(budgets, perUnit, entry, state.cash());
				quantity = (int) Math.max(0, Math.min(Integer.MAX_VALUE, tightest.getValue()));
				checks.add(quantity >= 1
						? Check.pass("QUANTITY", Layer.CAPITAL,
								"Sized to " + quantity + ": the most every limit allows (tightest: " + tightest.getKey() + ").")
						: Check.fail("QUANTITY", Layer.CAPITAL,
								"Not even 1 fits: " + tightest.getKey() + " allows none at this stop distance."));
			} else if (plan.quantity() < 1) {
				checks.add(Check.fail("QUANTITY", Layer.CAPITAL, "Quantity must be at least 1."));
			} else {
				quantity = plan.quantity();
				checks.add(Check.pass("QUANTITY", Layer.CAPITAL, "Quantity " + quantity + " as planned."));
			}
			risk = perUnit.multiply(BigDecimal.valueOf(quantity));
			BigDecimal value = entry.multiply(BigDecimal.valueOf(quantity));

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

		// ---- PLAN: written down, worth the risk
		String reason = plan.reason() == null ? "" : plan.reason().trim();
		checks.add(reason.length() >= MIN_REASON_LENGTH
				? Check.pass("PLAN_REASON", Layer.PLAN, "Reason written down.")
				: Check.fail("PLAN_REASON", Layer.PLAN,
						"Write why you are taking this trade (at least " + MIN_REASON_LENGTH + " characters)."));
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
		return new Decision(approved, quantity, entry, risk.setScale(2, RoundingMode.HALF_UP), List.copyOf(checks));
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
