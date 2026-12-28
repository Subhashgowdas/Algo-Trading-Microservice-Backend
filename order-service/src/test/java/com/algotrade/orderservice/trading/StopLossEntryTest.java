package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.Side;

/**
 * Stop-loss entries (SL and SL-M), and positions closed where the exchange takes no SL-M or market order: the
 * stop goes as SL with a limit a little beyond it, a refused market exit goes again as a limit order, and one
 * left unfilled is cancelled and sent at the price of then.
 */
class StopLossEntryTest {

	private final ScriptedBroker broker = new ScriptedBroker();
	private final TradingHarness h = new TradingHarness(broker);

	{
		broker.listener = h.manager;
	}

	@AfterEach
	void journalRebuildsTheTables() {
		for (TradePlan plan : h.plans) {
			assertThat(h.journalDifferences(plan.getId())).as("journal replay of plan " + plan.getId()).isEmpty();
		}
	}

	private long open() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		return id;
	}

	private static BigDecimal bd(String value) {
		return new BigDecimal(value);
	}

	// ---------------------------------------------------------------- entries at a live broker

	@Test
	void aStopLossEntryGoesWithItsTriggerAndLimit() {
		long id = h.submitStopEntry(ScriptedBroker.CODE, Side.LONG, "102", "102.5", "100", "108", 10);

		OrderRequest sent = broker.placed.getFirst();
		assertThat(sent.type()).isEqualTo(OrderType.SL);
		assertThat(sent.triggerPrice()).isEqualByComparingTo("102");
		assertThat(sent.limitPrice()).isEqualByComparingTo("102.5");

		broker.trigger(sent.tag());
		assertThat(h.order(id, OrderRole.ENTRY).getTriggeredAt()).isNotNull();
		assertThat(h.eventTypes(id)).contains("ORDER_TRIGGERED");
		broker.fill(sent.tag(), "102.20");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
	}

	@Test
	void aWaitingStopLossEntryMovesItsTriggerAndLimitInOneChange() {
		long id = h.submitStopEntry(ScriptedBroker.CODE, Side.LONG, "102", "102.5", "100", "108", 10);

		h.change(id, new PlanPrices(bd("101.5"), bd("101"), bd("99"), null), "change-0001");

		assertThat(broker.modifies).singleElement().satisfies(m -> {
			assertThat(m.limitPrice()).isEqualByComparingTo("101.5");
			assertThat(m.triggerPrice()).isEqualByComparingTo("101");
		});
		TradePlan plan = h.plan(id);
		assertThat(plan.getEntryTrigger()).isEqualByComparingTo("101");
		assertThat(plan.getEntryPrice()).isEqualByComparingTo("101.5");
		assertThat(plan.getStopPrice()).isEqualByComparingTo("99");
		assertThat(plan.getRiskAmount()).isEqualByComparingTo("25"); // (101.5 − 99) × 10
	}

	@Test
	void onlyThePricesItsTypeHasCanChange() {
		long market = h.submitStopEntry(ScriptedBroker.CODE, Side.LONG, "102", null, "100", "108", 10);
		long limit = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null);

		assertThatThrownBy(() -> h.change(market, new PlanPrices(bd("103"), null, null, null), "change-0001"))
				.hasMessageContaining("only its trigger");
		assertThatThrownBy(() -> h.change(limit, new PlanPrices(null, bd("98"), null, null), "change-0002"))
				.hasMessageContaining("no trigger");
	}

	// ---------------------------------------------------------------- on paper

	@Test
	void onPaperAnSlMarketEntryFillsOnceItsTriggerIsReached() {
		h.price("100");
		long id = h.submitStopEntry("PAPER", Side.LONG, "102", null, "100", "108", 10);

		h.price("101.95");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
		h.price("102.10");

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("102.10");
	}

	@Test
	void onPaperAGapPastTheLimitLeavesTheEntryWaitingAtItsLimit() {
		h.price("100");
		long id = h.submitStopEntry("PAPER", Side.LONG, "102", "102.5", "100", "108", 10);

		h.price("103"); // past both: triggered, not filled
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
		assertThat(h.order(id, OrderRole.ENTRY).getTriggeredAt()).isNotNull();
		h.price("101.80"); // back under the trigger: it is a limit order now

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("102.5");
	}

	// ---------------------------------------------------------------- closing without SL-M or market orders

	@Test
	void whereNoSlMarketIsTakenTheStopHasALimitBeyondIt() {
		broker.stopType = OrderType.SL;

		long id = open();

		BrokerOrder stop = h.order(id, OrderRole.STOP);
		assertThat(stop.getType()).isEqualTo(OrderType.SL);
		assertThat(stop.getTriggerPrice()).isEqualByComparingTo("98");
		assertThat(stop.getLimitPrice()).isEqualByComparingTo("97"); // 1% below, to the tick

		h.change(id, null, "99", null, "change-0001");
		assertThat(broker.modifies).singleElement().satisfies(m -> {
			assertThat(m.triggerPrice()).isEqualByComparingTo("99");
			assertThat(m.limitPrice()).isEqualByComparingTo("98");
		});
	}

	@Test
	void aStopThatIsReachedButNotFilledIsReplacedByAnExit() {
		broker.stopType = OrderType.SL;
		long id = open();
		BrokerOrder stop = h.order(id, OrderRole.STOP);
		broker.trigger(stop.getTag());

		h.manager.overdue(stop.getId());

		assertThat(stop.getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(h.order(id, OrderRole.EXIT).getType()).isEqualTo(OrderType.MARKET);
		broker.fill(h.order(id, OrderRole.EXIT).getTag(), "95");
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.STOP);
	}

	@Test
	void aRefusedMarketExitGoesAgainAsALimitOrder() {
		long id = open();
		broker.noMarketOrders = true;
		broker.last = bd("101");

		h.manager.exit(TradingHarness.USER, id);

		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(exit.getType()).isEqualTo(OrderType.LIMIT);
		assertThat(exit.getLimitPrice()).isEqualByComparingTo("99.95"); // 1% under 101, to the tick
		assertThat(h.eventTypes(id)).contains("EXIT_AT_LIMIT");
		broker.fill(exit.getTag(), "100.90");
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.MANUAL);
	}

	@Test
	void anExitLeftUnfilledFollowsThePrice() {
		long id = open();
		broker.noMarketOrders = true;
		broker.last = bd("101");
		h.manager.exit(TradingHarness.USER, id);
		BrokerOrder first = h.order(id, OrderRole.EXIT);
		broker.last = bd("98");

		h.manager.overdue(first.getId());

		assertThat(first.getStatus()).isEqualTo(OrderStatus.CANCELLED);
		BrokerOrder second = h.order(id, OrderRole.EXIT);
		assertThat(second.getId()).isNotEqualTo(first.getId());
		assertThat(second.getLimitPrice()).isEqualByComparingTo("97");
		assertThat(h.eventTypes(id)).contains("EXIT_UNFILLED");
	}

	@Test
	void withoutAPriceARefusedExitPutsTheStopBack() {
		long id = open();
		broker.noMarketOrders = true;

		h.manager.exit(TradingHarness.USER, id);

		assertThat(h.plan(id).isExitRequested()).isFalse();
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(h.eventTypes(id)).contains("EXIT_FAILED");
	}

	@Test
	void afterAPartFillOnlyTheUnitsLeftAreClosed() {
		long id = open();
		BrokerOrder stop = h.order(id, OrderRole.STOP);

		broker.cancelledAfter(stop.getTag(), 4); // the broker cancelled the stop after 4 of 10

		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(exit.getQuantity()).isEqualTo(6);
		assertThat(stop.getFilledQuantity()).isEqualTo(4);
		assertThat(h.eventTypes(id)).contains("PARTIAL_FILL");
	}

	@Test
	void anExitAskedForBeforeARestartIsSentAfterIt() {
		long id = open();
		broker.noMarketOrders = true;
		broker.last = bd("101");
		h.manager.exit(TradingHarness.USER, id);
		BrokerOrder unsaved = h.order(id, OrderRole.EXIT); // the process stopped before the second exit was stored
		h.orders.remove(unsaved);
		h.events.removeIf(e -> unsaved.getId().equals(e.getOrderId()));

		h.manager.resumeExit(id);

		assertThat(h.order(id, OrderRole.EXIT).getType()).isEqualTo(OrderType.LIMIT);
		assertThat(h.order(id, OrderRole.EXIT).getStatus()).isEqualTo(OrderStatus.OPEN);
	}
}
