package com.algotrade.orderservice.discipline;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.support.DefaultRules;

/**
 * The seeded defaults on a ₹10,00,000 account: deployable 80% = ₹8,00,000; risk per trade 2% =
 * ₹16,000; position size and capital utilization 20% each = ₹1,60,000; daily loss 3% = ₹24,000; weekly 6% = ₹48,000.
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
		assertThat(check(decision, "QUANTITY").message()).contains("maximum position size");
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
	void aStopLossEntryIsJudgedAtItsLimitTheWorstItFillsAt() {
		// Buy once 101 is reached, at 101.50 at most; stop 99.50: 2 at risk, ₹1,60,000 / 101.50 = 1,576 units.
		Decision decision = decide(stopEntry(Side.LONG, EntryType.SL, "101.5", "101", "99.5", "105"), FRESH, PRICE_100);

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.entryPrice()).isEqualByComparingTo("101.5");
		assertThat(decision.quantity()).isEqualTo(1576);
		assertThat(check(decision, "ENTRY_TRIGGER").passed()).isTrue();
	}

	@Test
	void anSlMarketEntryIsJudgedAtItsTrigger() {
		Decision decision = decide(stopEntry(Side.SHORT, EntryType.SL_M, null, "99", "101", "95"), FRESH, PRICE_100);

		assertThat(decision.approved()).as(decision.failures().toString()).isTrue();
		assertThat(decision.entryPrice()).isEqualByComparingTo("99");
	}

	@Test
	void aStopLossEntryWaitsBeyondThePriceWithItsLimitBeyondTheTrigger() {
		assertThat(failed(decide(stopEntry(Side.LONG, EntryType.SL_M, null, "100", "98", "104"), FRESH, PRICE_100)))
				.containsExactly("ENTRY_TRIGGER"); // at the price already: it would go out at once
		assertThat(failed(decide(stopEntry(Side.LONG, EntryType.SL, "100.5", "101", "99", "105"), FRESH, PRICE_100)))
				.containsExactly("ENTRY_TRIGGER"); // it could not fill once triggered
		assertThat(failed(decide(stopEntry(Side.LONG, EntryType.SL, "102", "101", "101.5", "105"), FRESH, PRICE_100)))
				.containsExactly("PLAN_SHAPE"); // the stop would be hit as soon as it is in
		assertThat(failed(decide(stopEntry(Side.LONG, EntryType.SL_M, null, null, "98", "104"), FRESH, PRICE_100)))
				.containsExactly("PLAN_SHAPE");
		assertThat(failed(decide(stopEntry(Side.LONG, EntryType.SL_M, null, "110", "108", "116"), FRESH, PRICE_100)))
				.isEmpty(); // it waits for a breakout, however far
		assertThat(failed(decide(stopEntry(Side.LONG, EntryType.SL, "110", "106", "104", "128"), FRESH, PRICE_100)))
				.containsExactly("PRICE_BAND"); // once triggered it could pay 3.77% more
	}

	private static PlanRequest stopEntry(Side side, EntryType type, String limit, String trigger, String stop,
			String target) {
		return new PlanRequest("PAPER", "NSE:INFY", side, type, limit == null ? null : bd(limit),
				trigger == null ? null : bd(trigger), bd(stop), bd(target), null, EntryChoices.NONE);
	}

	@Test
	void aClosedMarketTakesOnlyOrdersThatWaitForIt() {
		MarketSession closed = new MarketSession(false, NOW.plusSeconds(3600), false);
		MarketSession open = new MarketSession(true, NOW.plusSeconds(3600), false);

		assertThat(failed(at(closed, Variety.REGULAR))).containsExactly("MARKET_OPEN");
		assertThat(at(closed, Variety.AMO).approved()).isTrue();
		assertThat(at(closed, Variety.GTT).approved()).isTrue();
		assertThat(at(open, Variety.REGULAR).approved()).isTrue();
		assertThat(failed(at(open, Variety.AMO))).containsExactly("MARKET_OPEN");
	}

	/** A limit entry on a price of the day before when the market is closed. */
	private static Decision at(MarketSession market, Variety variety) {
		Quote last = market.open() ? PRICE_100 : new Quote("NSE:INFY", bd("100"), NOW.minusSeconds(60_000));
		PlanRequest plan = new PlanRequest("ZERODHA", "NSE:INFY", Side.LONG, EntryType.LIMIT, bd("99"), null, bd("97"), bd("105"),
				null, new EntryChoices(Product.CNC, variety, Validity.DAY, null, null));
		return DisciplineEngine.decide(plan, DEFAULTS, FRESH, last, null, null, market, Contract.PLAIN, Margin.FULL_VALUE, NOW);
	}

	@Test
	void priceMustBeKnownFreshAndNearTheLimit() {
		assertThat(failed(decide(longPlan(null), FRESH, null))).contains("PRICE_AVAILABLE", "PLAN_SHAPE");

		Quote stale = new Quote("NSE:INFY", bd("100"), NOW.minusSeconds(10));
		assertThat(failed(decide(longPlan(null), FRESH, stale))).containsExactly("PRICE_FRESH");

		Decision above = decide(plan(Side.LONG, EntryType.LIMIT, "105", "103", "115", null), FRESH, PRICE_100);
		assertThat(failed(above)).containsExactly("PRICE_BAND");
		assertThat(check(above, "PRICE_BAND").message()).isEqualTo("The limit is 5.00% above the last price ₹100.00; at most"
				+ " 2% is allowed.");
		Decision waiting = decide(plan(Side.LONG, EntryType.LIMIT, "95", "93", "105", null), FRESH, PRICE_100);
		assertThat(failed(waiting)).as("it only waits for a better price").isEmpty();
		assertThat(failed(decide(plan(Side.SHORT, EntryType.LIMIT, "95", "97", "85", null), FRESH, PRICE_100)))
				.containsExactly("PRICE_BAND");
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
		assertThat(sized.largest()).isEqualTo(new Decision.Largest(1500, "today's loss limit"));
		// Asked for fewer: the ticket still says how far it could go, and what stops it there.
		assertThat(decide(longPlan(10), state, PRICE_100).largest()).isEqualTo(sized.largest());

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
		assertThat(failed(planned)).containsExactly("CAPITAL_UTILIZATION", "POSITION_SIZE"); // paid in full: both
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
		assertThat(sized.largest().quantity()).isEqualTo(900);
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

	/** ₹2,50,000 free on a ₹10,00,000 account: ₹50,000 is left of the ₹8,00,000 that may be used. */
	private static final AccountState LOW_CASH = new AccountState(bd("1000000"), bd("250000"), 0, BigDecimal.ZERO, 0,
			BigDecimal.ZERO, BigDecimal.ZERO, 0, null, null);

	private static Decision withMargin(PlanRequest plan, AccountState state, Margin margin) {
		return DisciplineEngine.decide(plan, DEFAULTS, state, PRICE_100, null, null, Contract.PLAIN, margin, NOW);
	}

	@Test
	void theFundsCheckComparesTheBrokersMarginWithTheAvailableMargin() {
		// 1,000 at ₹100 is ₹1,00,000, twice the available margin; Zerodha blocks ₹20 a share for it.
		assertThat(failed(withMargin(longPlan(1000), LOW_CASH, Margin.FULL_VALUE))).contains("FUNDS");

		Decision decision = withMargin(longPlan(1000), LOW_CASH, Margin.of(bd("20"), "Zerodha's margin"));

		assertThat(failed(decision)).doesNotContain("FUNDS");
		assertThat(check(decision, "FUNDS").message()).isEqualTo(
				"Required margin ₹20000.00 (Zerodha's margin) is within the available margin of ₹50000.00.");
		assertThat(decision.blockedAmount()).isEqualByComparingTo("20000");

		Decision tooBig = withMargin(longPlan(1000), LOW_CASH, Margin.of(bd("60"), "Zerodha's margin"));
		assertThat(check(tooBig, "FUNDS").message()).isEqualTo(
				"Required margin ₹60000.00 (Zerodha's margin) is more than the available margin of ₹50000.00"
						+ " (80% of your capital, less ₹750000.00 in use).");
	}

	/** ₹1,00,000 with a 60% limit, and position limits wide enough not to bind. */
	private static final TradingRules SIXTY_PERCENT = rules(Map.of("capital.deployable.percent", "60",
			"exposure.maxPosition.percent", "100", "exposure.maxCapitalUtilization.percent", "100", "risk.perTrade.percent", "10", "risk.dailyLoss.percent", "20",
			"risk.weeklyLoss.percent", "20"));

	private static TradingRules rules(Map<String, String> changed) {
		return TradingRules.from(key -> changed.getOrDefault(key, DefaultRules.VALUES.get(key)));
	}

	private static AccountState oneLakh(String cash) {
		return new AccountState(bd("100000"), bd(cash), 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0, null,
				null);
	}

	@Test
	void ofOneLakhAtSixtyPercentOnlySixtyThousandMayBeUsed() {
		Decision fits = DisciplineEngine.decide(longPlan(600), SIXTY_PERCENT, oneLakh("100000"), PRICE_100, NOW);
		Decision over = DisciplineEngine.decide(longPlan(601), SIXTY_PERCENT, oneLakh("100000"), PRICE_100, NOW);
		Decision sized = DisciplineEngine.decide(longPlan(null), SIXTY_PERCENT, oneLakh("100000"), PRICE_100, NOW);

		assertThat(failed(fits)).doesNotContain("FUNDS");
		assertThat(failed(over)).contains("FUNDS");
		assertThat(sized.quantity()).isEqualTo(600);
	}

	@Test
	void theMarginInUseComesOffTheSixtyPercentNotOffTheWholeBalance() {
		// ₹33,987 in positions: ₹66,013 is free, but only ₹26,013 of the ₹60,000 is left.
		AccountState state = oneLakh("66013");

		assertThat(DisciplineEngine.status(SIXTY_PERCENT, state, NOW).availableMargin()).isEqualByComparingTo("26013");
		assertThat(DisciplineEngine.status(SIXTY_PERCENT, state, NOW).deployablePercent()).isEqualByComparingTo("60");
		assertThat(DisciplineEngine.status(SIXTY_PERCENT, state, NOW).usedMargin()).isEqualByComparingTo("33987");
		assertThat(DisciplineEngine.decide(longPlan(null), SIXTY_PERCENT, state, PRICE_100, NOW).quantity()).isEqualTo(260);
	}

	@Test
	void theAvailableMarginIsNeverBelowZeroNorAboveTheFreeCash() {
		// ₹70,000 in use is past the ₹60,000 limit (it was lowered since).
		assertThat(DisciplineEngine.status(SIXTY_PERCENT, oneLakh("30000"), NOW).availableMargin()).isEqualByComparingTo("0");
		// All of it may be used: what is free is what there is.
		assertThat(DisciplineEngine.status(rules(Map.of("capital.deployable.percent", "100")), oneLakh("40000"), NOW)
				.availableMargin()).isEqualByComparingTo("40000");
	}

	// ---------------------------------------------------------------- options

	private static Decision onOption(PlanRequest plan, TradingRules rules, String premiumToday, String cover) {
		AccountState state = new AccountState(bd("1000000"), bd("1000000"), 0, BigDecimal.ZERO, 0, BigDecimal.ZERO,
				BigDecimal.ZERO, 0, null, null, null, new OptionUse(bd(premiumToday), bd(cover)));
		return DisciplineEngine.decide(plan, rules, state, PRICE_100, null, null, Contract.PLAIN,
				Margin.of(bd("100"), "Zerodha's margin"), NOW);
	}

	@Test
	void premiumPaidInADayStaysWithinItsLimit() {
		// 5% of ₹8,00,000 is ₹40,000 a day; ₹30,000 is spent, so 100 more at ₹100 fit and 101 do not.
		assertThat(failed(onOption(longPlan(100), DEFAULTS, "30000", "0"))).doesNotContain("OPTION_PREMIUM");
		assertThat(failed(onOption(longPlan(101), DEFAULTS, "30000", "0"))).containsExactly("OPTION_PREMIUM");

		Decision sized = onOption(longPlan(null), DEFAULTS, "30000", "0");
		assertThat(sized.quantity()).isEqualTo(100);
		assertThat(check(sized, "QUANTITY").message()).contains("option premium per day");
	}

	@Test
	void anUncoveredSaleNeedsTheRuleThatAllowsIt() {
		PlanRequest sale = plan(Side.SHORT, EntryType.MARKET, null, "102", "95", 50);
		TradingRules notAllowed = rules(Map.of("strategy.undefinedRisk.allowed", "false"));

		assertThat(failed(onOption(sale, notAllowed, "0", "0"))).containsExactly("OPTION_COVER");
		assertThat(failed(onOption(sale, notAllowed, "0", "49"))).containsExactly("OPTION_COVER");
		assertThat(failed(onOption(sale, notAllowed, "0", "50"))).isEmpty();
		assertThat(check(onOption(sale, DEFAULTS, "0", "0"), "OPTION_COVER").message()).contains("Your rules allow it");
	}

	@Test
	void theOptionRulesLeaveSharesAndFuturesAlone() {
		assertThat(decide(longPlan(100), FRESH, PRICE_100).checks()).extracting(Check::code)
				.doesNotContain("OPTION_PREMIUM", "OPTION_COVER");
	}

	@Test
	void sizingByAvailableMarginUsesTheMargin() {
		// The full value: ₹50,000 buys 500 at ₹100. At a ₹20 margin a share it covers 2,500, so the risk of a
		// trade (₹16,000 at ₹2 a share) allows it and, with room for the exposure, the money is what binds.
		TradingRules wide = rules(Map.of("exposure.maxPosition.percent", "100"));
		assertThat(withMargin(longPlan(null), LOW_CASH, Margin.FULL_VALUE).quantity()).isEqualTo(500);

		Decision decision = DisciplineEngine.decide(longPlan(null), wide, LOW_CASH, PRICE_100, null, null, Contract.PLAIN,
				Margin.of(bd("20"), "Zerodha's margin"), NOW);

		assertThat(decision.quantity()).isEqualTo(2500);
		assertThat(decision.blockedAmount()).isEqualByComparingTo("50000");
	}

	@Test
	void exposureAndCapitalUsedAreTwoLimitsJudgedApart() {
		// 2,000 at ₹100 is worth ₹2,00,000, above the ₹1,60,000 position size, whatever margin is paid for it
		assertThat(failed(withMargin(longPlan(2000), FRESH, Margin.FULL_VALUE)))
				.contains("POSITION_SIZE", "CAPITAL_UTILIZATION");
		Decision onMargin = withMargin(longPlan(2000), FRESH, Margin.of(bd("20"), "Zerodha's margin"));
		assertThat(failed(onMargin)).containsExactly("POSITION_SIZE");
		assertThat(onMargin.contractValue()).isEqualByComparingTo("200000");
		assertThat(onMargin.blockedAmount()).isEqualByComparingTo("40000");
		assertThat(check(onMargin, "POSITION_SIZE").message()).isEqualTo("Position size ₹200000.00, more"
				+ " than 20% of deployable capital (₹160000.00).");

		// 1,000 is worth ₹1,00,000, within the position size; its margin of ₹1,61,000 is above the capital one may use
		Decision costly = withMargin(longPlan(1000), FRESH, Margin.of(bd("161"), "Zerodha's margin"));
		assertThat(failed(costly)).containsExactly("CAPITAL_UTILIZATION");
		assertThat(check(costly, "CAPITAL_UTILIZATION").message()).isEqualTo("Capital used ₹161000.00 (margin),"
				+ " more than 20% of deployable capital (₹160000.00).");
	}

	@Test
	void aContractsValueIsShownAndNotLimited() {
		// 10 units a quantity at the 2,000 strike: ₹20,000 of exposure each, for a premium of ₹1,000
		Contract option = new Contract(bd("10"), null, null, null).struckAt(bd("2000"));

		Decision nine = decide(longPlan(9), null, option);
		assertThat(nine.contractValue()).isEqualByComparingTo("180000");
		assertThat(nine.blockedAmount()).isEqualByComparingTo("9000");
		assertThat(nine.approved()).as(nine.failures().toString()).isTrue();
		assertThat(nine.checks()).extracting(Check::code).doesNotContain("POSITION_SIZE");

		// what it costs still is: a fifth of the ₹8,00,000 is 160 at ₹1,000 each
		assertThat(decide(longPlan(null), null, option).quantity()).isEqualTo(160);
		assertThat(decide(longPlan(null), null, option).largest().limit()).isEqualTo("maximum capital utilization");
	}

	// ---------------------------------------------------------------- adding to a position

	private static final TradingRules ONE_POSITION = rules(Map.of("exposure.maxOpenPositions", "1"));

	/** 500 bought at ₹110, ₹2 of risk each, closed one in it 10 seconds ago. */
	private static AccountState holding(Side side) {
		return new AccountState(bd("1000000"), bd("945000"), 1, bd("1000"), 1, BigDecimal.ZERO, BigDecimal.ZERO, 0, null,
				NOW.minusSeconds(10), null, OptionUse.NONE, SectorUse.NONE,
				Map.of(side, new HeldPosition(500, bd("55000"), bd("55000"), bd("1000"))));
	}

	private static Decision adding(PlanRequest plan, AccountState state) {
		return DisciplineEngine.decide(plan, ONE_POSITION, state, PRICE_100, NOW);
	}

	@Test
	void averagingIsNotASecondPosition() {
		Decision more = adding(longPlan(500), holding(Side.LONG));

		assertThat(more.approved()).as(more.failures().toString()).isTrue();
		assertThat(check(more, "OPEN_POSITIONS").message()).isEqualTo("Adds to your 500 bought: the average becomes ₹105.00."
				+ " It stays one position: 1 of 1 open.");
		assertThat(check(more, "RISK_PER_TRADE").message()).startsWith("Risk ₹2000.00 with the position you hold is within");
		// the other way round it is a position of its own
		assertThat(failed(adding(plan(Side.SHORT, EntryType.MARKET, null, "102", "95", 10), holding(Side.LONG))))
				.containsExactly("OPEN_POSITIONS", "REENTRY_WAIT");
	}

	@Test
	void averagingNeverGetsAroundTheLimitsOfOnePosition() {
		// ₹1,60,000 a position, ₹55,000 of it in use: 1,050 more at ₹100
		assertThat(adding(longPlan(null), holding(Side.LONG)).quantity()).isEqualTo(1050);
		assertThat(failed(adding(longPlan(1051), holding(Side.LONG)))).containsExactly("CAPITAL_UTILIZATION", "POSITION_SIZE");
		// ₹16,000 a trade, ₹1,000 of it at risk already: 750 more at ₹20 each
		PlanRequest wide = plan(Side.LONG, EntryType.MARKET, null, "80", "140", 751);
		assertThat(failed(adding(wide, holding(Side.LONG)))).containsExactly("RISK_PER_TRADE");
	}

	@Test
	void withoutTheBrokersMarginTheFullValueIsCountedAndSaidSo() {
		Decision decision = withMargin(longPlan(100), FRESH, Margin.fullValue("Zerodha gives no margin for an order."));

		assertThat(check(decision, "FUNDS").message())
				.endsWith("Counted at the full value: Zerodha gives no margin for an order.");
		assertThat(decision.blockedAmount()).isEqualByComparingTo("10000");
	}

	@Test
	void oneSectorTakesNoMoreThanItsShareOfTheCapital() {
		// 40% of the ₹8,00,000 deployable is ₹3,20,000; ₹2,50,000 of it is in Information Technology already
		AccountState inIt = in(new SectorUse("Information Technology", bd("250000")));

		Decision asked = decide(longPlan(800), inIt, PRICE_100); // ₹80,000 more
		Decision sized = decide(longPlan(null), inIt, PRICE_100);

		assertThat(failed(asked)).containsExactly("SECTOR");
		assertThat(check(asked, "SECTOR").message()).startsWith("Information Technology would use ₹330000.00");
		assertThat(sized.approved()).isTrue();
		assertThat(sized.quantity()).isEqualTo(700);
		assertThat(failed(decide(longPlan(800), in(SectorUse.NONE), PRICE_100))).isEmpty(); // no sector known: not counted
	}

	private static AccountState in(SectorUse sector) {
		return new AccountState(bd("1000000"), bd("1000000"), 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO, 0,
				null, null, null, OptionUse.NONE, sector);
	}

	@Test
	void theMostAffordableNeedsNoStop() {
		// 20% of ₹8,00,000 of exposure: 1,600 at ₹100, bought in full or on margin; 8,000 at ₹20 a share with room for it
		assertThat(DisciplineEngine.affordable(DEFAULTS, FRESH, "NSE:INFY", Side.LONG, bd("100"), 1, Contract.PLAIN, Margin.FULL_VALUE)
				.quantity()).isEqualTo(1600);
		assertThat(DisciplineEngine.affordable(DEFAULTS, FRESH, "NSE:INFY", Side.LONG, bd("100"), 1, null, Margin.of(bd("20"), "margin"))
				.quantity()).isEqualTo(1600);
		assertThat(DisciplineEngine.affordable(rules(Map.of("exposure.maxPosition.percent", "100")), FRESH, "NSE:INFY", Side.LONG,
				bd("100"), 1, null, Margin.of(bd("20"), "margin")).quantity()).isEqualTo(8000);
		assertThat(DisciplineEngine.affordable(DEFAULTS, FRESH, "NSE:INFY", Side.LONG, bd("100"), 75, null, Margin.FULL_VALUE)
				.quantity()).as("whole lots").isEqualTo(1575);
		assertThat(DisciplineEngine.affordable(DEFAULTS, FRESH, "NSE:INFY", Side.SHORT, bd("100"), 1, null, Margin.unknown("not read"))
				.quantity()).isZero();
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
