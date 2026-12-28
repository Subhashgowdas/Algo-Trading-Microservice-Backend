package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.OptionUse;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;

/** How recent plans become the engine's view of the account. */
class AccountStateServiceTest {

	// Thursday 17 Dec 2026 in IST: the day started at 18:30Z the evening before, the week on Monday.
	private static final Instant WEEK = Instant.parse("2026-12-14T18:30:00Z").minusSeconds(86_400); // Mon 00:00 IST
	private static final Instant DAY = Instant.parse("2026-12-16T18:30:00Z");
	private static final BigDecimal CASH = new BigDecimal("900000");

	@Test
	void anEmptyAccountHasOnlyItsCash() {
		AccountState state = AccountStateService.of(List.of(), CASH, DAY, WEEK, null, null, new PlanInstrument("NSE:INFY", null, null));

		assertThat(state.capital()).isEqualByComparingTo("900000");
		assertThat(state.openPositions()).isZero();
		assertThat(state.openRisk()).isEqualByComparingTo("0");
		assertThat(state.lastLossAt()).isNull();
	}

	@Test
	void activePlansAddTheirBlockedMoneyAndRiskBack() {
		TradePlan waiting = plan("ZERODHA", "NSE:INFY", DAY.plusSeconds(60));
		TradePlan open = plan("PAPER", "NSE:TCS", DAY.plusSeconds(120));
		open.entryFilled(new BigDecimal("100"), DAY.plusSeconds(130));

		AccountState state = AccountStateService.of(List.of(waiting, open), CASH, DAY, WEEK, null, null, PlanInstrument.NONE);

		assertThat(state.capital()).isEqualByComparingTo("920000"); // two plans of 100 × ₹100 set aside
		assertThat(state.cash()).isEqualByComparingTo("900000");
		assertThat(state.openPositions()).isEqualTo(2);
		assertThat(state.openRisk()).isEqualByComparingTo("400");
		assertThat(state.entriesToday()).isEqualTo(2);
	}

	@Test
	void moneyIsPerBrokerButBehaviourCountsEverywhere() {
		TradePlan zerodha = plan("ZERODHA", "NSE:INFY", DAY.plusSeconds(60));
		TradePlan paper = plan("PAPER", "NSE:TCS", DAY.plusSeconds(120));

		AccountState state = AccountStateService.of(List.of(zerodha, paper), CASH, DAY, WEEK, "ZERODHA", null, PlanInstrument.NONE);

		assertThat(state.capital()).isEqualByComparingTo("910000"); // only the Zerodha plan's ₹10,000 added back
		assertThat(state.openPositions()).isEqualTo(1);
		assertThat(state.openRisk()).isEqualByComparingTo("200");
		assertThat(state.entriesToday()).as("entries at any broker count").isEqualTo(2);
	}

	@Test
	void lossesAreCountedByDayWeekAndBroker() {
		TradePlan lastWeek = closed("PAPER", "NSE:INFY", WEEK.minusSeconds(3600), "-900");
		TradePlan monday = closed("PAPER", "NSE:INFY", WEEK.plusSeconds(3600), "-300");
		TradePlan paperToday = closed("PAPER", "NSE:TCS", DAY.plusSeconds(600), "-200");
		TradePlan zerodhaToday = closed("ZERODHA", "NSE:INFY", DAY.plusSeconds(1200), "-100");

		List<TradePlan> recent = List.of(lastWeek, monday, paperToday, zerodhaToday);
		AccountState all = AccountStateService.of(recent, CASH, DAY, WEEK, null, null, new PlanInstrument("NSE:INFY", null, null));
		AccountState paperOnly = AccountStateService.of(recent, CASH, DAY, WEEK, null, "PAPER", new PlanInstrument("NSE:INFY", null, null));

		assertThat(all.realizedToday()).isEqualByComparingTo("-300");
		assertThat(paperOnly.realizedToday()).isEqualByComparingTo("-200");
		assertThat(all.realizedThisWeek()).isEqualByComparingTo("-600"); // last week's loss is not counted
		assertThat(all.lossStreakToday()).isEqualTo(2);
		assertThat(all.lastLossAt()).isEqualTo(DAY.plusSeconds(1200));
		assertThat(all.lastExitOfInstrument()).isEqualTo(DAY.plusSeconds(1200));
	}

	@Test
	void aWinEndsTheLossStreakAndRejectedPlansAreNotEntries() {
		TradePlan loss = closed("PAPER", "NSE:INFY", DAY.plusSeconds(600), "-200");
		TradePlan win = closed("PAPER", "NSE:INFY", DAY.plusSeconds(1200), "150");
		TradePlan rejected = TradePlan.decided(7, request("PAPER", "NSE:INFY"),
				new Decision(false, 100, new BigDecimal("100"), new BigDecimal("200"), List.of()), DAY.plusSeconds(1300));

		AccountState state = AccountStateService.of(List.of(loss, win, rejected), CASH, DAY, WEEK, null, null, new PlanInstrument("NSE:TCS", null, null));

		assertThat(state.lossStreakToday()).isZero();
		assertThat(state.lastLossAt()).isEqualTo(DAY.plusSeconds(600));
		assertThat(state.entriesToday()).isEqualTo(2);
		assertThat(state.lastExitOfInstrument()).isNull();
	}

	// ---------------------------------------------------------------- options

	private static final InstrumentSnapshot CALL_31 = option("CE", "2026-12-31", "24100");

	@Test
	void premiumCountsTodaysOptionsBoughtFilledOrStillWaiting() {
		TradePlan filled = optionPlan(Side.LONG, CALL_31, DAY.plusSeconds(60));
		filled.entryFilled(new BigDecimal("90"), DAY.plusSeconds(70)); // filled below its ₹100
		TradePlan waiting = optionPlan(Side.LONG, CALL_31, DAY.plusSeconds(120));
		TradePlan yesterday = optionPlan(Side.LONG, CALL_31, DAY.minusSeconds(60));
		yesterday.entryFilled(new BigDecimal("100"), DAY.minusSeconds(50));
		TradePlan sold = optionPlan(Side.SHORT, CALL_31, DAY.plusSeconds(180));
		TradePlan shares = plan("PAPER", "NSE:INFY", DAY.plusSeconds(240));

		assertThat(use(List.of(filled, waiting, yesterday, sold, shares), null).premiumToday())
				.isEqualByComparingTo("19000"); // 100 x ₹90 and 100 x ₹100
	}

	@Test
	void anOptionHeldCoversASaleOfTheSameTypeExpiringNoLater() {
		TradePlan held = optionPlan(Side.LONG, CALL_31, DAY);
		held.entryFilled(new BigDecimal("100"), DAY.plusSeconds(10));

		assertThat(use(List.of(held), option("CE", "2026-12-31", "24300")).cover()).isEqualByComparingTo("100");
		assertThat(use(List.of(held), option("CE", "2026-12-24", "24300")).cover()).isEqualByComparingTo("100");
		assertThat(use(List.of(held), option("CE", "2027-01-07", "24300")).cover()).as("outlives the cover")
				.isEqualByComparingTo("0");
		assertThat(use(List.of(held), option("PE", "2026-12-31", "24000")).cover()).as("a call covers no put")
				.isEqualByComparingTo("0");
		assertThat(use(List.of(held), null).cover()).as("no option in the plan").isNull();
	}

	@Test
	void anOptionAlreadySoldUsesUpTheCover() {
		TradePlan held = optionPlan(Side.LONG, CALL_31, DAY);
		held.entryFilled(new BigDecimal("100"), DAY.plusSeconds(10));
		TradePlan sold = optionPlan(Side.SHORT, option("CE", "2026-12-31", "24300"), DAY.plusSeconds(20));

		assertThat(use(List.of(held, sold), CALL_31).cover()).isEqualByComparingTo("0");
	}

	// ---------------------------------------------------------------- strategies

	@Test
	void theLegsOfAStrategyAreOneTradeForTheLimitsThatCountTrades() {
		TradePlan bought = leg(1, Side.LONG, DAY.plusSeconds(60));
		TradePlan sold = leg(1, Side.SHORT, DAY.plusSeconds(60));
		TradePlan alone = plan("PAPER", "NSE:INFY", DAY.plusSeconds(90));

		AccountState state = AccountStateService.of(List.of(bought, sold, alone), CASH, DAY, WEEK, "PAPER", null,
				PlanInstrument.NONE);

		assertThat(state.openPositions()).isEqualTo(2);
		assertThat(state.entriesToday()).isEqualTo(2);
		assertThat(state.capital().subtract(state.cash())).isEqualByComparingTo("30000"); // every leg's margin counts
	}

	@Test
	void aStrategyWinsOrLosesAsAWholeOnceItsLastLegIsClosed() {
		TradePlan won = closedLeg(1, "104", DAY.plusSeconds(100));
		TradePlan lost = closedLeg(1, "98", DAY.plusSeconds(110));
		assertThat(streak(List.of(won, lost))).as("+400 and -200: a win").isZero();

		TradePlan stillOpen = leg(2, Side.LONG, DAY.plusSeconds(120));
		stillOpen.entryFilled(new BigDecimal("100"), DAY.plusSeconds(121));
		TradePlan lostFirst = closedLeg(2, "98", DAY.plusSeconds(130));
		assertThat(streak(List.of(stillOpen, lostFirst))).as("not over yet").isZero();

		stillOpen.close(new BigDecimal("99"), ExitReason.MANUAL, DAY.plusSeconds(140));
		assertThat(streak(List.of(stillOpen, lostFirst))).as("one loss, not two").isEqualTo(1);
	}

	@Test
	void theLegsOfAStrategyCoverNothingSoldBesideIt() {
		TradePlan bought = leg(1, Side.LONG, DAY);
		bought.entryFilled(new BigDecimal("100"), DAY.plusSeconds(10));

		assertThat(use(List.of(bought), option("CE", "2026-12-31", "24300")).cover()).isEqualByComparingTo("0");
	}

	private static int streak(List<TradePlan> recent) {
		return AccountStateService.of(recent, CASH, DAY, WEEK, "PAPER", null, PlanInstrument.NONE).lossStreakToday();
	}

	/** As a strategy's legs are entered: with a limit, no stop and no target of its own. */
	private static TradePlan leg(long strategyId, Side side, Instant at) {
		TradePlan plan = TradePlan.decided(7, new PlanRequest("PAPER", "NFO:NIFTY24100CE", side, EntryType.LIMIT,
				new BigDecimal("100"), null, null, 100), new Decision(true, 100, new BigDecimal("100"), new BigDecimal("200"),
						List.of(), BigDecimal.ONE, null, new BigDecimal("10000"), null), at);
		plan.keep(new PlanFacts(null, null, CALL_31, null, null));
		plan.partOf(strategyId);
		return plan;
	}

	private static TradePlan closedLeg(long strategyId, String exit, Instant closedAt) {
		TradePlan plan = leg(strategyId, Side.LONG, closedAt.minusSeconds(50));
		plan.entryFilled(new BigDecimal("100"), closedAt.minusSeconds(40));
		plan.close(new BigDecimal(exit), ExitReason.MANUAL, closedAt);
		return plan;
	}

	private static OptionUse use(List<TradePlan> recent, InstrumentSnapshot contract) {
		return AccountStateService.of(recent, CASH, DAY, WEEK, "PAPER", null, new PlanInstrument(null, contract, null)).options();
	}

	private static InstrumentSnapshot option(String type, String expiry, String strike) {
		return new InstrumentSnapshot("ZERODHA", DAY, "NIFTY", type, java.time.LocalDate.parse(expiry),
				new BigDecimal(strike), 75, SettlementType.CASH, "NSE:NIFTY 50");
	}

	/** An accepted plan of 100 units of {@code contract} at ₹100. */
	private static TradePlan optionPlan(Side side, InstrumentSnapshot contract, Instant at) {
		TradePlan plan = TradePlan.decided(7, new PlanRequest("PAPER", "NFO:NIFTY" + contract.strike() + contract.instrumentType(),
				side, EntryType.MARKET, null, new BigDecimal(side == Side.LONG ? "98" : "102"),
				new BigDecimal(side == Side.LONG ? "104" : "96"), 100),
				new Decision(true, 100, new BigDecimal("100"), new BigDecimal("200"), List.of(), BigDecimal.ONE, null,
						new BigDecimal("10000"), null), at);
		plan.keep(new PlanFacts(null, null, contract, null, null));
		return plan;
	}

	// ---------------------------------------------------------------- helpers

	/** An accepted long plan of 100 units at ₹100 with a ₹2 stop. */
	private static TradePlan plan(String broker, String instrument, Instant at) {
		return TradePlan.decided(7, request(broker, instrument),
				new Decision(true, 100, new BigDecimal("100"), new BigDecimal("200"), List.of()), at);
	}

	private static TradePlan closed(String broker, String instrument, Instant closedAt, String pnlPerHundred) {
		TradePlan plan = plan(broker, instrument, closedAt.minusSeconds(300));
		plan.entryFilled(new BigDecimal("100"), closedAt.minusSeconds(290));
		BigDecimal exit = new BigDecimal("100").add(new BigDecimal(pnlPerHundred).movePointLeft(2));
		plan.close(exit, ExitReason.MANUAL, closedAt);
		return plan;
	}

	private static PlanRequest request(String broker, String instrument) {
		return new PlanRequest(broker, instrument, Side.LONG, EntryType.MARKET, null, new BigDecimal("98"),
				new BigDecimal("104"), 100);
	}
}
