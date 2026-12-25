package com.algotrade.orderservice.discipline;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Variety;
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
				bd("101"), null), FRESH, PRICE_100);

		assertThat(failed(decision)).containsExactly("REWARD_TO_RISK");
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
		assertThat(decision.checks()).hasSize(15);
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

	// ---------------------------------------------------------------- the broker's instrument list

	static final Listing NIFTY_FUT = new Listing.Listed("Zerodha", bd("0.05"), 75, java.time.LocalDate.parse("2026-12-29"));

	private static Decision decide(PlanRequest plan, Listing listing) {
		return DisciplineEngine.decide(plan, DEFAULTS, FRESH, PRICE_100, listing, NOW);
	}

	@Test
	void aListedInstrumentIsSizedInWholeLots() {
		// The largest position allows 1,600 at ₹100: 21 lots of 75 is 1,575.
		Decision decision = decide(longPlan(null), NIFTY_FUT);

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.quantity()).isEqualTo(1575);
		assertThat(check(decision, "QUANTITY").message()).contains("21 lots of 75");
		assertThat(check(decision, "LISTED").message()).contains("tick 0.05, lot 75");
		assertThat(check(decision, "TICK_SIZE").passed()).isTrue();
	}

	@Test
	void notEvenOneLotIsRefused() {
		Decision decision = decide(longPlan(null), new Listing.Listed("Zerodha", bd("0.05"), 2000, null));

		assertThat(decision.quantity()).isZero();
		assertThat(failed(decision)).containsExactly("QUANTITY");
		assertThat(check(decision, "QUANTITY").message()).contains("Not even 1 lot of 2000").contains("1600");
	}

	@Test
	void aPlannedQuantityMustBeWholeLots() {
		assertThat(failed(decide(longPlan(100), NIFTY_FUT))).containsExactly("QUANTITY");
		assertThat(check(decide(longPlan(100), NIFTY_FUT), "QUANTITY").message()).contains("use 75 or 150");
		assertThat(check(decide(longPlan(50), NIFTY_FUT), "QUANTITY").message()).contains("use 75.");
		assertThat(decide(longPlan(150), NIFTY_FUT).approved()).isTrue();
	}

	@Test
	void pricesMustBeOnTheTick() {
		Decision decision = decide(plan(Side.LONG, EntryType.LIMIT, "99.03", "97.01", "105", null), NIFTY_FUT);

		assertThat(failed(decision)).containsExactly("TICK_SIZE");
		assertThat(check(decision, "TICK_SIZE").message()).contains("entry 99.03", "stop 97.01").doesNotContain("target");
		assertThat(decide(plan(Side.LONG, EntryType.LIMIT, "99.05", "97.1", "105", null), NIFTY_FUT).approved()).isTrue();
	}

	@Test
	void anInstrumentNotOnTheListOrWithoutTodaysListIsRefused() {
		Decision notListed = decide(longPlan(null), new Listing.NotListed("NSE:INFYY is not on Zerodha's list of instruments."));
		Decision noList = decide(longPlan(null), new Listing.Unavailable("Zerodha's instrument list for today is loading."));

		assertThat(failed(notListed)).containsExactly("LISTED");
		assertThat(check(notListed, "LISTED").message()).contains("INFYY");
		assertThat(failed(noList)).containsExactly("LISTED");
		assertThat(notListed.checks()).extracting(Check::code).doesNotContain("TICK_SIZE");
	}

	@Test
	void paperHasNoListAndNoListChecks() {
		assertThat(decide(longPlan(null), (Listing) null).checks()).extracting(Check::code)
				.doesNotContain("LISTED", "TICK_SIZE");
	}

	@Test
	void anIcebergNeedsAtLeastOneUnitPerLeg() {
		var iceberg = new com.algotrade.orderservice.broker.model.EntryChoices(null,
				com.algotrade.orderservice.broker.model.Variety.ICEBERG, null, null, 4);
		PlanRequest three = longPlan(3).with(iceberg);
		PlanRequest twoLots = longPlan(150).with(iceberg);

		assertThat(failed(decide(three, (Listing) null))).containsExactly("ICEBERG_LEGS");
		assertThat(decide(longPlan(4).with(iceberg), (Listing) null).approved()).isTrue();
		assertThat(failed(decide(twoLots, NIFTY_FUT))).containsExactly("ICEBERG_LEGS");
		assertThat(check(decide(twoLots, NIFTY_FUT), "ICEBERG_LEGS").message()).contains("4 lots").contains("has 2");
		assertThat(decide(longPlan(300).with(iceberg), NIFTY_FUT).approved()).isTrue();
	}

	private static Decision decide(PlanRequest plan, AccountState state, Quote quote) {
		return DisciplineEngine.decide(plan, DEFAULTS, state, quote, NOW);
	}

	private static PlanRequest longPlan(Integer quantity) {
		return plan(Side.LONG, EntryType.MARKET, null, "98", "104", quantity);
	}

	private static PlanRequest plan(Side side, EntryType type, String entry, String stop, String target,
			Integer quantity) {
		return new PlanRequest("PAPER", "NSE:INFY", side, type, entry == null ? null : bd(entry), bd(stop), bd(target),
				quantity);
	}

	private static java.util.List<String> failed(Decision decision) {
		return decision.failures().stream().map(Check::code).toList();
	}

	private static Check check(Decision decision, String code) {
		return decision.checks().stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow();
	}

	// ---------------------------------------------------------------- contract multiplier and freeze limit

	private static Decision decide(PlanRequest plan, Listing listing, Contract contract) {
		return DisciplineEngine.decide(plan, DEFAULTS, FRESH, PRICE_100, listing, null, contract, NOW);
	}

	@Test
	void aMultipliedContractIsSizedAndRiskedOnItsUnits() {
		// One quantity is 10 units: ₹1,000 of position and ₹20 of risk a quantity; the position limit allows 160.
		Decision decision = decide(longPlan(null), null, new Contract(bd("10"), null, null, null));

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.quantity()).isEqualTo(160);
		assertThat(decision.riskAmount()).isEqualByComparingTo("3200");
		assertThat(decision.multiplier()).isEqualByComparingTo("10");
		assertThat(check(decision, "MULTIPLIER").message()).contains("10 units");

		Decision planned = decide(longPlan(200), null, new Contract(bd("10"), null, null, null));
		assertThat(failed(planned)).containsExactly("POSITION_SIZE");
	}

	@Test
	void anUnknownMultiplierIsNeverGuessed() {
		Decision decision = decide(longPlan(null), null, new Contract(null, null, null, "No contract multiplier for X."));

		assertThat(decision.approved()).isFalse();
		assertThat(failed(decision)).containsExactly("MULTIPLIER");
		assertThat(check(decision, "MULTIPLIER").message()).isEqualTo("No contract multiplier for X.");
		assertThat(decide(longPlan(null), null, Contract.PLAIN).checks()).noneMatch(c -> c.code().equals("MULTIPLIER"));
	}

	@Test
	void sizingStopsAtTheFreezeLimitAndAPlanAboveItIsRefused() {
		Contract freeze900 = new Contract(BigDecimal.ONE, 900, "INFY on NSE", null);
		Decision sized = decide(longPlan(null), null, freeze900);
		assertThat(sized.approved()).as(sized.failures().toString()).isTrue();
		assertThat(sized.quantity()).isEqualTo(900);
		assertThat(check(sized, "QUANTITY").message()).contains("the freeze limit of 900 for INFY on NSE");
		assertThat(check(sized, "FREEZE_QUANTITY").passed()).isTrue();

		Decision above = decide(longPlan(1000), null, freeze900);
		assertThat(failed(above)).containsExactly("FREEZE_QUANTITY");
		assertThat(check(above, "FREEZE_QUANTITY").message()).contains("Use 900 or fewer");

		// whole lots under the limit: 1,000 allows 13 lots of 75
		Decision lots = decide(longPlan(null), NIFTY_FUT, new Contract(BigDecimal.ONE, 1000, "NIFTY on NFO", null));
		assertThat(lots.quantity()).isEqualTo(975);
		assertThat(check(decide(longPlan(1050), NIFTY_FUT, new Contract(BigDecimal.ONE, 1000, "NIFTY on NFO", null)),
				"FREEZE_QUANTITY").message()).contains("Use 975 or fewer");
	}

	// ---------------------------------------------------------------- intraday (MIS)

	@Test
	void anIntradayEntryOnlyWhileThereIsTimeBeforeOurExit() {
		PlanRequest mis = longPlan(null).with(new com.algotrade.orderservice.broker.model.EntryChoices(
				com.algotrade.orderservice.broker.model.Product.MIS, null, null, null, null));
		// NOW is 10:30 IST.
		Intraday today = new Intraday(Instant.parse("2026-12-17T09:30:00Z"), Instant.parse("2026-12-17T09:45:00Z"),
				Instant.parse("2026-12-17T09:55:00Z"));

		Decision open = DisciplineEngine.decide(mis, DEFAULTS, FRESH, PRICE_100, null, today, NOW);
		assertThat(open.approved()).as(open.failures().toString()).isTrue();
		assertThat(check(open, "MIS_CUTOFF").message()).isEqualTo("Intraday entries are open until 15:00."
				+ " AlgoTrade closes it at 15:15, before the broker's 15:25 square-off.");

		Decision late = DisciplineEngine.decide(mis, DEFAULTS, FRESH,
				new Quote("NSE:INFY", bd("100"), Instant.parse("2026-12-17T09:30:00Z")), null, today,
				Instant.parse("2026-12-17T09:30:00Z"));
		assertThat(late.approved()).isFalse();
		assertThat(check(late, "MIS_CUTOFF").passed()).isFalse();
		assertThat(check(late, "MIS_CUTOFF").message()).startsWith("Intraday entries closed at 15:00.");

		assertThat(check(DisciplineEngine.decide(mis, DEFAULTS, FRESH, PRICE_100, null, null, NOW), "MIS_CUTOFF")
				.passed()).isFalse();
		assertThat(decide(longPlan(null), FRESH, PRICE_100).checks()).noneMatch(c -> c.code().equals("MIS_CUTOFF"));
	}

	// ---------------------------------------------------------------- the broker's margin

	/** ₹50,000 free on a ₹10,00,000 account: the free funds bind before the largest position does. */
	private static final AccountState LOW_CASH = new AccountState(bd("1000000"), bd("50000"), 0, BigDecimal.ZERO, 0,
			BigDecimal.ZERO, BigDecimal.ZERO, 0, null, null);

	private static Decision withMargin(PlanRequest plan, AccountState state, Margin margin) {
		return DisciplineEngine.decide(plan, DEFAULTS, state, PRICE_100, null, null, Contract.PLAIN, margin, NOW);
	}

	@Test
	void theFundsCheckComparesTheBrokersMarginWithTheFreeFunds() {
		// 1,000 at ₹100 is ₹1,00,000, twice the free funds; Zerodha blocks ₹20 a share for it.
		assertThat(failed(withMargin(longPlan(1000), LOW_CASH, Margin.FULL_VALUE))).contains("FUNDS");

		Decision decision = withMargin(longPlan(1000), LOW_CASH, Margin.of(bd("20"), "Zerodha's margin"));

		assertThat(failed(decision)).doesNotContain("FUNDS");
		assertThat(check(decision, "FUNDS").message()).isEqualTo(
				"Free funds ₹50000.00 cover the margin of ₹20000.00 (Zerodha's margin).");
		assertThat(decision.blockedAmount()).isEqualByComparingTo("20000");

		Decision tooBig = withMargin(longPlan(1000), LOW_CASH, Margin.of(bd("60"), "Zerodha's margin"));
		assertThat(check(tooBig, "FUNDS").message()).isEqualTo(
				"Needs a margin of ₹60000.00 (Zerodha's margin); free funds are ₹50000.00.");
	}

	@Test
	void sizingByFreeFundsUsesTheMargin() {
		// The full value: ₹50,000 buys 500 at ₹100. A ₹20 margin a share lets the largest position (1,600) bind.
		assertThat(withMargin(longPlan(null), LOW_CASH, Margin.FULL_VALUE).quantity()).isEqualTo(500);

		Decision decision = withMargin(longPlan(null), LOW_CASH, Margin.of(bd("20"), "Zerodha's margin"));

		assertThat(decision.quantity()).isEqualTo(1600);
		assertThat(decision.blockedAmount()).isEqualByComparingTo("32000");
	}

	@Test
	void theLargestPositionStaysOnTheFullValue() {
		// 2,000 at ₹100 is ₹2,00,000, above the ₹1,60,000 limit, however small its margin.
		Decision decision = withMargin(longPlan(2000), FRESH, Margin.of(bd("1"), "Zerodha's margin"));

		assertThat(failed(decision)).contains("POSITION_SIZE").doesNotContain("FUNDS");
	}

	@Test
	void withoutTheBrokersMarginTheFullValueIsCountedAndSaidSo() {
		Decision decision = withMargin(longPlan(100), FRESH, Margin.fullValue("Zerodha gives no margin for an order."));

		assertThat(check(decision, "FUNDS").message())
				.endsWith("Counted at the full value: Zerodha gives no margin for an order.");
		assertThat(decision.blockedAmount()).isEqualByComparingTo("10000");
	}

	@Test
	void anUnknownMarginFailsTheFundsCheck() {
		Decision decision = withMargin(plan(Side.SHORT, EntryType.MARKET, null, "102", "96", 10), FRESH,
				Margin.unknown("Selling an option needs the broker's margin for it."));

		assertThat(failed(decision)).contains("FUNDS");
		assertThat(check(decision, "FUNDS").message()).isEqualTo("Selling an option needs the broker's margin for it.");
	}

	static BigDecimal bd(String value) {
		return new BigDecimal(value);
	}
}
