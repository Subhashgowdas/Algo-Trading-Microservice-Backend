package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.discipline.AccountState;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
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
		AccountState state = AccountStateService.of(List.of(), CASH, DAY, WEEK, null, null, "NSE:INFY");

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

		AccountState state = AccountStateService.of(List.of(waiting, open), CASH, DAY, WEEK, null, null, null);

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

		AccountState state = AccountStateService.of(List.of(zerodha, paper), CASH, DAY, WEEK, "ZERODHA", null, null);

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
		AccountState all = AccountStateService.of(recent, CASH, DAY, WEEK, null, null, "NSE:INFY");
		AccountState paperOnly = AccountStateService.of(recent, CASH, DAY, WEEK, null, "PAPER", "NSE:INFY");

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

		AccountState state = AccountStateService.of(List.of(loss, win, rejected), CASH, DAY, WEEK, null, null, "NSE:TCS");

		assertThat(state.lossStreakToday()).isZero();
		assertThat(state.lastLossAt()).isEqualTo(DAY.plusSeconds(600));
		assertThat(state.entriesToday()).isEqualTo(2);
		assertThat(state.lastExitOfInstrument()).isNull();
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
				new BigDecimal("104"), 100, "a reason here");
	}
}
