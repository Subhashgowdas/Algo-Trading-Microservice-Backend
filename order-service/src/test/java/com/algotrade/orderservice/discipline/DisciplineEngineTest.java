package com.algotrade.orderservice.discipline;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.support.DefaultRules;

/**
 * The seeded defaults on a ₹10,00,000 account: deployable 80% = ₹8,00,000; risk per trade 2% =
 * ₹16,000; largest position 20% = ₹1,60,000; daily loss 3% = ₹24,000; weekly 6% = ₹48,000.
 */
class DisciplineEngineTest {

	private static final Instant NOW = Instant.parse("2026-12-17T05:00:00Z");
	private static final Quote PRICE_100 = new Quote("NSE:INFY", bd("100"), NOW.minusSeconds(1));

	static final TradingRules DEFAULTS = TradingRules.from(DefaultRules.VALUES::get);

	private static final AccountState FRESH = new AccountState(bd("1000000"), bd("1000000"), 0, BigDecimal.ZERO, 0,
			BigDecimal.ZERO, BigDecimal.ZERO, 0, null, null);

	@Test
	void aGoodPlanIsSizedToTheTightestLimit() {
		// Stop 2 away: risk allows 8,000; the largest position (₹1,60,000 at ₹100) allows 1,600.
		Decision decision = decide(longPlan(null), FRESH, PRICE_100);

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.quantity()).isEqualTo(1600);
		assertThat(decision.riskAmount()).isEqualByComparingTo("3200");
		assertThat(check(decision, "QUANTITY").message()).contains("largest position");
	}

	@Test
	void aWideStopIsSizedByRiskPerTrade() {
		// Stop 20 away: risk allows 800 (₹16,000 / ₹20), fewer than the position limit's 1,600.
		Decision decision = decide(plan(Side.LONG, EntryType.MARKET, null, "80", "140", null), FRESH, PRICE_100);

		assertThat(decision.quantity()).isEqualTo(800);
		assertThat(decision.riskAmount()).isEqualByComparingTo("16000");
	}

	@Test
	void aPlannedQuantityAboveTheRiskLimitIsRefused() {
		Decision decision = decide(plan(Side.LONG, EntryType.MARKET, null, "80", "140", 1000), FRESH, PRICE_100);

		assertThat(decision.approved()).isFalse();
		assertThat(failed(decision)).containsExactly("RISK_PER_TRADE");
	}

	@Test
	void noPlanNoOrder() {
		Decision decision = decide(new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET, null, bd("98"),
				bd("101"), null, "fomo"), FRESH, PRICE_100);

		assertThat(failed(decision)).containsExactlyInAnyOrder("PLAN_REASON", "REWARD_TO_RISK");
	}

	@Test
	void stopAndTargetMustBeOnTheRightSides() {
		Decision longWrong = decide(plan(Side.LONG, EntryType.MARKET, null, "102", "110", null), FRESH, PRICE_100);
		Decision shortRight = decide(plan(Side.SHORT, EntryType.MARKET, null, "102", "95", null), FRESH, PRICE_100);

		assertThat(failed(longWrong)).containsExactly("PLAN_SHAPE");
		assertThat(longWrong.quantity()).isZero();
		assertThat(shortRight.approved()).as(shortRight.failures().toString()).isTrue();
	}

	@Test
	void priceMustBeKnownFreshAndNearTheLimit() {
		assertThat(failed(decide(longPlan(null), FRESH, null))).contains("PRICE_AVAILABLE", "PLAN_SHAPE");

		Quote stale = new Quote("NSE:INFY", bd("100"), NOW.minusSeconds(10));
		assertThat(failed(decide(longPlan(null), FRESH, stale))).containsExactly("PRICE_FRESH");

		Decision farLimit = decide(plan(Side.LONG, EntryType.LIMIT, "95", "93", "105", null), FRESH, PRICE_100);
		assertThat(failed(farLimit)).containsExactly("PRICE_BAND");
		Decision nearLimit = decide(plan(Side.LONG, EntryType.LIMIT, "99", "97", "105", null), FRESH, PRICE_100);
		assertThat(nearLimit.approved()).isTrue();
		assertThat(nearLimit.entryPrice()).isEqualByComparingTo("99");
	}

	@Test
	void theDailyLossBudgetCountsLossesAndOpenRisk() {
		// ₹24,000 a day: ₹15,000 lost and ₹6,000 at risk in open positions leave ₹3,000.
		AccountState state = new AccountState(bd("1000000"), bd("900000"), 1, bd("6000"), 2, bd("-15000"),
				bd("-15000"), 1, NOW.minusSeconds(3600), null);

		Decision sized = decide(longPlan(null), state, PRICE_100);
		assertThat(sized.approved()).isTrue();
		assertThat(sized.quantity()).isEqualTo(1500); // ₹3,000 / ₹2
		assertThat(check(sized, "QUANTITY").message()).contains("today's loss limit");

		assertThat(failed(decide(longPlan(1600), state, PRICE_100))).containsExactly("DAILY_LOSS");
	}

	@Test
	void aUsedUpDailyLimitStopsTrading() {
		AccountState state = new AccountState(bd("1000000"), bd("1000000"), 0, BigDecimal.ZERO, 3, bd("-24000"),
				bd("-24000"), 1, NOW.minusSeconds(3600), null);

		Decision decision = decide(longPlan(null), state, PRICE_100);
		assertThat(failed(decision)).contains("QUANTITY", "DAILY_LOSS");
		assertThat(DisciplineEngine.status(DEFAULTS, state, NOW).halted()).anyMatch(r -> r.contains("loss limit"));
	}

	@Test
	void behaviourGuards() {
		AccountState afterLosses = new AccountState(bd("1000000"), bd("1000000"), 5, BigDecimal.ZERO, 6, bd("-3000"),
				bd("-3000"), 3, NOW.minusSeconds(5 * 60), NOW.minusSeconds(10 * 60));

		assertThat(failed(decide(longPlan(null), afterLosses, PRICE_100)))
				.containsExactlyInAnyOrder("OPEN_POSITIONS", "ENTRIES_PER_DAY", "LOSS_STREAK", "LOSS_COOLDOWN",
						"REENTRY_WAIT");
	}

	@Test
	void pausesEndOnTime() {
		AccountState later = new AccountState(bd("1000000"), bd("1000000"), 0, BigDecimal.ZERO, 1, bd("-1000"),
				bd("-1000"), 1, NOW.minusSeconds(15 * 60), NOW.minusSeconds(30 * 60));

		Decision decision = decide(longPlan(null), later, PRICE_100);
		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(DisciplineEngine.status(DEFAULTS, later, NOW).cooldownUntil()).isNull();
	}

	@Test
	void everyCheckIsReportedInLayerOrder() {
		Decision decision = decide(longPlan(null), FRESH, PRICE_100);

		assertThat(decision.checks()).extracting(Check::layer).isSortedAccordingTo(Enum::compareTo);
		assertThat(decision.checks()).hasSize(16);
		assertThat(decision.checks().getFirst().code()).isEqualTo("KILL_SWITCH");
	}

	@Test
	void theKillSwitchRefusesEveryEntryAndShowsInTheStatus() {
		AccountState stopped = FRESH.withKillSwitch("too many losses today");

		Decision decision = decide(longPlan(null), stopped, PRICE_100);
		DisciplineStatus status = DisciplineEngine.status(DEFAULTS, stopped, NOW);

		assertThat(failed(decision)).containsExactly("KILL_SWITCH");
		assertThat(check(decision, "KILL_SWITCH").message()).contains("too many losses today");
		assertThat(status.halted()).containsExactly("Kill switch is on: too many losses today");
	}

	// ---------------------------------------------------------------- helpers

	private static Decision decide(PlanRequest plan, AccountState state, Quote quote) {
		return DisciplineEngine.decide(plan, DEFAULTS, state, quote, NOW);
	}

	private static PlanRequest longPlan(Integer quantity) {
		return plan(Side.LONG, EntryType.MARKET, null, "98", "104", quantity);
	}

	private static PlanRequest plan(Side side, EntryType type, String entry, String stop, String target,
			Integer quantity) {
		return new PlanRequest("PAPER", "NSE:INFY", side, type, entry == null ? null : bd(entry), bd(stop), bd(target),
				quantity, "Breakout above the 20-day high on volume");
	}

	private static java.util.List<String> failed(Decision decision) {
		return decision.failures().stream().map(Check::code).toList();
	}

	private static Check check(Decision decision, String code) {
		return decision.checks().stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow();
	}

	static BigDecimal bd(String value) {
		return new BigDecimal(value);
	}
}
