package com.algotrade.orderservice.paper;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.ExitReason;
import com.algotrade.orderservice.trading.OrderRole;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradingHarness;

/** The paper broker's fill rules and money, through the same order manager a live broker uses. */
class PaperTradingFlowTest {

	private final TradingHarness h = new TradingHarness();

	@AfterEach
	void journalRebuildsTheTables() {
		for (TradePlan plan : h.plans) {
			assertThat(h.journalDifferences(plan.getId())).as("journal replay of plan " + plan.getId()).isEmpty();
		}
	}

	@Test
	void aMarketEntryFillsAndTheTargetClosesItWithProfit() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("100");
		assertThat(h.account.getCash()).isEqualByComparingTo("990000");
		assertThat(h.paperBook).filteredOn(o -> o.getStatus() == PaperOrder.Status.OPEN).hasSize(2);

		h.price("103");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		h.price("104.5");

		TradePlan plan = h.plan(id);
		assertThat(plan.getExitReason()).isEqualTo(ExitReason.TARGET);
		assertThat(plan.getExitPrice()).isEqualByComparingTo("104"); // a limit never fills better than its price
		assertThat(plan.getRealizedPnl()).isEqualByComparingTo("400");
		assertThat(h.account.getCash()).isEqualByComparingTo("1000400");
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(h.paperBook).noneMatch(o -> o.getStatus() == PaperOrder.Status.OPEN);
	}

	@Test
	void aGapThroughTheStopLosesMoreThanPlanned() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);

		h.price("95");

		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.STOP);
		assertThat(h.plan(id).getExitPrice()).isEqualByComparingTo("95");
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("-500");
		assertThat(h.order(id, OrderRole.TARGET).getStatus()).isEqualTo(OrderStatus.CANCELLED);
	}

	@Test
	void aLimitEntryWaitsForItsPrice() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.LIMIT, "99", "97", "105", 100, null);

		h.price("99.5");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
		h.price("98.7");

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("99");
	}

	@Test
	void aShortIsStoppedWhenThePriceRises() {
		h.price("100");
		long id = h.submit("PAPER", Side.SHORT, EntryType.MARKET, "100", "102", "95", 100, null);
		assertThat(h.order(id, OrderRole.STOP).getSide().name()).isEqualTo("BUY");

		h.price("102.5");

		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.STOP);
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("-250");
	}

	@Test
	void cancellingAWaitingPlanReturnsItsMoney() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.LIMIT, "99", "97", "105", 100, null);
		assertThat(h.account.getCash()).isEqualByComparingTo("990100");

		h.manager.cancel(TradingHarness.USER, id);

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(h.account.getCash()).isEqualByComparingTo("1000000");
		assertThat(h.paperBook).noneMatch(o -> o.getStatus() == PaperOrder.Status.OPEN);
	}

	@Test
	void aManualExitClosesAtTheLastPrice() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);
		h.price("101.25");

		h.manager.exit(TradingHarness.USER, id);

		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.MANUAL);
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("125");
		assertThat(h.paperBook).noneMatch(o -> o.getStatus() == PaperOrder.Status.OPEN);
	}

	@Test
	void aMarketOrderWithoutAPriceIsRefusedAndTheMoneyReturned() {
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.account.getCash()).isEqualByComparingTo("1000000");
	}
}
