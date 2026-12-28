package com.algotrade.orderservice.discipline;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Thousands of generated plans, accounts and rule sets against the engine, each checked for what
 * must always hold, whatever the numbers:
 * <ul>
 *   <li>approved exactly when every check passed;</li>
 *   <li>an approved plan is within every money limit, recomputed here independently;</li>
 *   <li>a plan the engine sized is the largest that fits (one more unit breaks a limit);</li>
 *   <li>the kill switch, a wrong-side stop or a used-up loss limit never pass;</li>
 *   <li>the same input always gives the same decision.</li>
 * </ul>
 * The seed is fixed, so a failure is repeatable; it is printed in the assertion message.
 */
class DisciplineEnginePropertyTest {

	private static final int CASES = 5_000;
	private static final long SEED = 20261217L;
	private static final Instant NOW = Instant.parse("2026-12-17T05:00:00Z");
	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	@Test
	void invariantsHoldForGeneratedCases() {
		Random random = new Random(SEED);
		int approved = 0;
		int sized = 0;
		for (int i = 0; i < CASES; i++) {
			Case c = Case.random(random);
			Decision d = DisciplineEngine.decide(c.plan, c.rules, c.state, c.quote, NOW);
			String label = "case " + i + " (seed " + SEED + "): " + c;

			assertThat(d.approved()).as(label).isEqualTo(d.checks().stream().allMatch(Check::passed));
			assertThat(d.checks()).as(label).extracting(Check::layer).isSortedAccordingTo(Enum::compareTo);
			assertThat(DisciplineEngine.decide(c.plan, c.rules, c.state, c.quote, NOW)).as(label).isEqualTo(d);

			if (c.state.killSwitch() != null || c.wrongSide || c.dailyUsedUp) {
				assertThat(d.approved()).as(label).isFalse();
			}
			if (d.approved()) {
				approved++;
				withinEveryLimit(c, d, label);
			}
			if (c.plan.quantity() == null && d.quantity() > 0 && passed(d, "PLAN_SHAPE")) {
				sized++;
				largestThatFits(c, d, label);
			}
		}
		// The generator must reach both outcomes often, or the test proves little.
		assertThat(approved).as("approved cases").isGreaterThan(CASES / 25);
		assertThat(sized).as("sized cases").isGreaterThan(CASES / 10);
	}

	private static void withinEveryLimit(Case c, Decision d, String label) {
		Limits l = Limits.of(c);
		BigDecimal perUnit = d.entryPrice().subtract(c.plan.stopPrice()).abs();
		BigDecimal risk = perUnit.multiply(BigDecimal.valueOf(d.quantity()));
		BigDecimal value = d.entryPrice().multiply(BigDecimal.valueOf(d.quantity()));
		assertThat(d.quantity()).as(label).isPositive();
		assertThat(risk).as(label + " risk per trade").isLessThanOrEqualTo(l.riskPerTrade);
		assertThat(risk).as(label + " daily loss").isLessThanOrEqualTo(l.dailyRemaining);
		assertThat(risk).as(label + " weekly loss").isLessThanOrEqualTo(l.weeklyRemaining);
		assertThat(value).as(label + " position").isLessThanOrEqualTo(l.positionCap);
		assertThat(value).as(label + " capital used").isLessThanOrEqualTo(l.utilizationCap);
		assertThat(value).as(label + " funds").isLessThanOrEqualTo(l.availableMargin);
		assertThat(c.state.openPositions()).as(label).isLessThan(c.rules.maxOpenPositions());
		assertThat(c.state.entriesToday()).as(label).isLessThan(c.rules.maxEntriesPerDay());
		assertThat(c.state.lossStreakToday()).as(label).isLessThan(c.rules.consecutiveLossesStop());
		BigDecimal reward = c.plan.targetPrice().subtract(d.entryPrice()).abs();
		assertThat(reward.divide(perUnit, 2, RoundingMode.HALF_UP)).as(label + " reward to risk")
				.isGreaterThanOrEqualTo(c.rules.minRewardToRisk());
	}

	private static void largestThatFits(Case c, Decision d, String label) {
		Limits l = Limits.of(c);
		BigDecimal perUnit = d.entryPrice().subtract(c.plan.stopPrice()).abs();
		BigDecimal one = BigDecimal.valueOf(d.quantity() + 1L);
		BigDecimal risk = perUnit.multiply(one);
		BigDecimal value = d.entryPrice().multiply(one);
		boolean breaks = risk.compareTo(l.riskPerTrade) > 0 || risk.compareTo(l.dailyRemaining) > 0
				|| risk.compareTo(l.weeklyRemaining) > 0 || value.compareTo(l.positionCap) > 0
				|| value.compareTo(l.utilizationCap) > 0 || value.compareTo(l.availableMargin) > 0;
		assertThat(breaks).as(label + ": " + (d.quantity() + 1) + " units would still fit").isTrue();
	}

	private static boolean passed(Decision d, String code) {
		return d.checks().stream().anyMatch(c -> c.code().equals(code) && c.passed());
	}

	/** The money limits, computed here from the rules (not by the engine). */
	private record Limits(BigDecimal availableMargin, BigDecimal riskPerTrade, BigDecimal positionCap, BigDecimal utilizationCap,
			BigDecimal dailyRemaining, BigDecimal weeklyRemaining) {

		static Limits of(Case c) {
			BigDecimal deployable = pct(c.state.capital(), c.rules.deployablePercent());
			BigDecimal openRisk = c.state.openRisk();
			BigDecimal daily = pct(deployable, c.rules.dailyLossPercent()).subtract(loss(c.state.realizedToday()))
					.subtract(openRisk);
			BigDecimal weekly = pct(deployable, c.rules.weeklyLossPercent()).subtract(loss(c.state.realizedThisWeek()))
					.subtract(openRisk);
			BigDecimal inUse = c.state.capital().subtract(c.state.cash());
			BigDecimal available = deployable.subtract(inUse).min(c.state.cash()).max(BigDecimal.ZERO);
			return new Limits(available, pct(deployable, c.rules.riskPerTradePercent()), pct(deployable, c.rules.maxPositionPercent()),
					pct(deployable, c.rules.maxUtilizationPercent()), daily, weekly);
		}

		private static BigDecimal pct(BigDecimal amount, BigDecimal percent) {
			return amount.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP);
		}

		private static BigDecimal loss(BigDecimal pnl) {
			return pnl.signum() < 0 ? pnl.negate() : BigDecimal.ZERO;
		}
	}

	/** One generated input, with what the generator deliberately broke. */
	private record Case(PlanRequest plan, TradingRules rules, AccountState state, Quote quote, boolean wrongSide,
			boolean dailyUsedUp) {

		static Case random(Random r) {
			TradingRules rules = new TradingRules(
					dec(r, 0.1, 5), r.nextBoolean(), dec(r, 0.5, 10), dec(r, 1, 15), dec(r, 20, 100), dec(r, 5, 50), dec(r, 5, 50),
					1 + r.nextInt(10), dec(r, 5, 100), dec(r, 1, 50), r.nextBoolean(), 1 + r.nextInt(10), r.nextInt(60),
					1 + r.nextInt(5), r.nextInt(60),
					dec(r, 0.5, 3), 1 + r.nextInt(10), 1 + r.nextInt(10), dec(r, 0.5, 5));

			BigDecimal capital = dec(r, 10_000, 5_000_000);
			boolean dailyUsedUp = r.nextInt(10) == 0;
			BigDecimal deployable = capital.multiply(rules.deployablePercent()).divide(HUNDRED, 2, RoundingMode.HALF_UP);
			// In use: from nothing to a little more than the deployable capital (into the reserve).
			BigDecimal cash = capital.subtract(deployable.multiply(dec(r, 0, 1.1))).setScale(2, RoundingMode.HALF_UP)
					.max(BigDecimal.ZERO);
			BigDecimal dailyLimit = deployable.multiply(rules.dailyLossPercent()).divide(HUNDRED, 2, RoundingMode.HALF_UP);
			BigDecimal realizedToday = dailyUsedUp ? dailyLimit.negate().subtract(BigDecimal.ONE)
					: dailyLimit.multiply(dec(r, -0.8, 0.5)).setScale(2, RoundingMode.HALF_UP);
			BigDecimal realizedWeek = realizedToday.add(dailyLimit.multiply(dec(r, -1, 1))).setScale(2, RoundingMode.HALF_UP);
			Instant lastLoss = r.nextInt(4) == 0 ? NOW.minus(Duration.ofMinutes(r.nextInt(120))) : null;
			Instant lastExit = r.nextInt(4) == 0 ? NOW.minus(Duration.ofMinutes(r.nextInt(120))) : null;
			AccountState state = new AccountState(capital, cash, r.nextInt(8), dailyLimit.multiply(dec(r, 0, 0.3))
					.setScale(2, RoundingMode.HALF_UP), r.nextInt(8), realizedToday, realizedWeek, r.nextInt(4), lastLoss,
					lastExit, r.nextInt(15) == 0 ? "stopped" : null);

			BigDecimal last = dec(r, 10, 5000);
			Quote quote = r.nextInt(20) == 0 ? null : new Quote("NSE:TEST", last, NOW.minusSeconds(r.nextInt(6)));
			Side side = r.nextBoolean() ? Side.LONG : Side.SHORT;
			EntryType type = r.nextInt(3) == 0 ? EntryType.LIMIT : EntryType.MARKET;
			BigDecimal entry = type == EntryType.LIMIT
					? last.multiply(dec(r, 0.95, 1.05)).setScale(2, RoundingMode.HALF_UP) : last;
			BigDecimal stopDistance = entry.multiply(dec(r, 0.002, 0.1)).setScale(2, RoundingMode.HALF_UP)
					.max(new BigDecimal("0.05"));
			BigDecimal targetDistance = stopDistance.multiply(dec(r, 0.5, 4)).setScale(2, RoundingMode.HALF_UP)
					.max(new BigDecimal("0.05"));
			boolean wrongSide = r.nextInt(10) == 0;
			int dir = (side == Side.LONG) != wrongSide ? 1 : -1;
			BigDecimal stop = entry.subtract(stopDistance.multiply(BigDecimal.valueOf(dir)));
			BigDecimal target = entry.add(targetDistance.multiply(BigDecimal.valueOf(dir)));
			Integer quantity = r.nextInt(3) == 0 ? 1 + r.nextInt(2000) : null;
			PlanRequest plan = new PlanRequest("PAPER", "NSE:TEST", side, type, type == EntryType.LIMIT ? entry : null,
					stop, target, quantity);
			return new Case(plan, rules, state, quote, wrongSide && stop.signum() > 0 && target.signum() > 0,
					dailyUsedUp);
		}

		private static BigDecimal dec(Random r, double min, double max) {
			return BigDecimal.valueOf(min + (max - min) * r.nextDouble()).setScale(2, RoundingMode.HALF_UP);
		}
	}
}
