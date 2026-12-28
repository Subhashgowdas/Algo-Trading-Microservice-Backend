package com.algotrade.orderservice.discipline;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** {@link Layer#BEHAVIOUR}: habits that lose money (too many entries, a losing streak, no pause). */
final class BehaviourChecks {

	private BehaviourChecks() {}

	static void add(List<Check> checks, PlanRequest plan, TradingRules rules, AccountState state, Instant now) {
		habits(checks, rules, state, now);
		if (state.heldOn(plan.side()).any()) {
			checks.add(Check.pass(CheckCode.REENTRY_WAIT, "Adds to the position you hold in " + plan.instrument() + "."));
			return;
		}
		checks.add(wait(CheckCode.REENTRY_WAIT, state.lastExitOfInstrument(), rules.reentryMinutes(), now,
				"No recent position in " + plan.instrument() + ".", "Wait before re-entering " + plan.instrument()));
	}

	/** The trader's day so far, whatever is traded next. */
	static void habits(List<Check> checks, TradingRules rules, AccountState state, Instant now) {
		checks.add(state.entriesToday() < rules.maxEntriesPerDay()
				? Check.pass(CheckCode.ENTRIES_PER_DAY,
						state.entriesToday() + " of " + rules.maxEntriesPerDay() + " entries used today.")
				: Check.fail(CheckCode.ENTRIES_PER_DAY,
						"All " + rules.maxEntriesPerDay() + " entries for today are used."));
		checks.add(state.lossStreakToday() < rules.consecutiveLossesStop()
				? Check.pass(CheckCode.LOSS_STREAK, state.lossStreakToday() + " losing trades in a row today.")
				: Check.fail(CheckCode.LOSS_STREAK, state.lossStreakToday()
						+ " losing trades in a row: trading is stopped for today."));
		checks.add(wait(CheckCode.LOSS_COOLDOWN, state.lastLossAt(), rules.cooldownAfterLossMinutes(), now,
				"No recent loss.", "Pause after a loss"));
	}

	/** {@code minutes} must have passed since {@code since} (null: nothing to wait for). */
	private static Check wait(CheckCode code, Instant since, int minutes, Instant now, String none, String what) {
		if (since == null) {
			return Check.pass(code, none);
		}
		Instant until = since.plus(Duration.ofMinutes(minutes));
		if (!now.isBefore(until)) {
			return Check.pass(code, what + ": " + minutes + " min has passed.");
		}
		long left = Math.max(1, Duration.between(now, until).toMinutes() + 1);
		return Check.fail(code, what + ": " + left + " more min (" + minutes + " min in all).");
	}
}
