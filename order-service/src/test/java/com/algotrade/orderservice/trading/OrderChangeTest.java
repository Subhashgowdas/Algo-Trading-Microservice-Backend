package com.algotrade.orderservice.trading;

import static com.algotrade.orderservice.trading.ScriptedBroker.Next.REJECT;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_LOST;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_PLACED;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Layer;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.Side;

/**
 * Changing a plan's prices: a change is its own row, sent once, and done only when the broker's
 * book shows the new price. The plan takes its new prices then, never before.
 */
class OrderChangeTest {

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

	private long limitLong() {
		return h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null);
	}

	private long openLong() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		return id;
	}

	private static String code(Runnable call) {
		try {
			call.run();
		} catch (TradingException e) {
			return e.getCode();
		}
		throw new AssertionError("not refused");
	}

	// ---------------------------------------------------------------- waiting for the entry

	@Test
	void whileTheEntryWaitsANewStopOrTargetOnlyChangesThePlan() {
		long id = limitLong();

		h.change(id, null, "98", "104", "change-0001");

		assertThat(broker.modifies).isEmpty();
		TradePlan plan = h.plan(id);
		assertThat(plan.getStopPrice()).isEqualByComparingTo("98");
		assertThat(plan.getTargetPrice()).isEqualByComparingTo("104");
		assertThat(plan.getRiskAmount()).isEqualByComparingTo("10"); // (99 − 98) × 10
		assertThat(h.eventTypes(id)).contains("PLAN_CHANGED");

		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "99");
		assertThat(h.order(id, OrderRole.STOP).getTriggerPrice()).isEqualByComparingTo("98");
		assertThat(h.order(id, OrderRole.TARGET).getLimitPrice()).isEqualByComparingTo("104");
	}

	@Test
	void aNewLimitChangesTheEntryAtTheBrokerAndThePlanOnceItShows() {
		long id = limitLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);

		h.change(id, "98.5", "96.5", null, "change-0001");

		assertThat(broker.modifies).singleElement().satisfies(m -> {
			assertThat(m.brokerOrderId()).isEqualTo(entry.getBrokerOrderId());
			assertThat(m.type()).isEqualTo(OrderType.LIMIT);
			assertThat(m.quantity()).isEqualTo(10);
			assertThat(m.limitPrice()).isEqualByComparingTo("98.5");
			assertThat(m.triggerPrice()).isNull();
		});
		assertThat(h.changesOf(id)).singleElement().satisfies(c -> assertThat(c.getState()).isEqualTo(OrderChange.State.DONE));
		assertThat(entry.getLimitPrice()).isEqualByComparingTo("98.5");
		assertThat(entry.getModifyCount()).isEqualTo(1);
		assertThat(entry.getChangeRequestedAt()).isNull();
		TradePlan plan = h.plan(id);
		assertThat(plan.getEntryPrice()).isEqualByComparingTo("98.5");
		assertThat(plan.getStopPrice()).isEqualByComparingTo("96.5");
		assertThat(plan.getRiskAmount()).isEqualByComparingTo("20");
		assertThat(plan.getBlockedAmount()).isEqualByComparingTo("985");
		assertThat(h.eventTypes(id)).contains("CHANGE_REQUESTED", "CHANGE_ACCEPTED", "ORDER_CHANGED", "PLAN_CHANGED");
	}

	@Test
	void anEntryThatFillsAtItsNewPriceBeforeTheChangeIsSeenGetsTheNewStop() {
		long id = limitLong();
		String tag = h.order(id, OrderRole.ENTRY).getTag();
		broker.changesNotApplied = true;
		h.change(id, "98.5", "96.5", null, "change-0001");
		assertThat(h.changesOf(id).getFirst().getState()).isEqualTo(OrderChange.State.ACCEPTED);

		broker.reprice(tag, "98.5", null); // the book changes, and the fill report carries the new price
		broker.fill(tag, "98.5");

		assertThat(h.changesOf(id).getFirst().getState()).isEqualTo(OrderChange.State.DONE);
		assertThat(h.order(id, OrderRole.STOP).getTriggerPrice()).isEqualByComparingTo("96.5");
	}

	@Test
	void anEntryThatFillsAtItsOldPriceKeepsTheOldPlan() {
		long id = limitLong();
		String tag = h.order(id, OrderRole.ENTRY).getTag();
		broker.changesNotApplied = true;
		h.change(id, "98.5", "96.5", null, "change-0001");

		broker.fill(tag, "99");
		h.manager.verifyChange(h.changesOf(id).getFirst().getId());

		OrderChange change = h.changesOf(id).getFirst();
		assertThat(change.getState()).isEqualTo(OrderChange.State.FAILED);
		assertThat(change.getMessage()).contains("FILLED before the change applied");
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("97");
		assertThat(h.order(id, OrderRole.STOP).getTriggerPrice()).isEqualByComparingTo("97");
	}

	// ---------------------------------------------------------------- open positions

	@Test
	void anOpenPositionsStopAndTargetChangeAtTheBroker() {
		long id = openLong();

		h.change(id, null, "99", "103", "change-0001");

		assertThat(broker.modifies).hasSize(2);
		assertThat(h.changesOf(id)).extracting(OrderChange::getState).containsOnly(OrderChange.State.DONE);
		assertThat(h.order(id, OrderRole.STOP).getTriggerPrice()).isEqualByComparingTo("99");
		assertThat(h.order(id, OrderRole.TARGET).getLimitPrice()).isEqualByComparingTo("103");
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("99");
		assertThat(h.plan(id).getTargetPrice()).isEqualByComparingTo("103");
		assertThat(h.plan(id).getRiskAmount()).isEqualByComparingTo("10"); // (100 − 99) × 10
	}

	@Test
	void theSameKeyAgainChangesNothing() {
		long id = openLong();

		h.change(id, null, "99", null, "change-0001");
		h.change(id, null, "99.5", null, "change-0001");

		assertThat(broker.modifies).hasSize(1);
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("99");
	}

	@Test
	void aChangeTheBrokerRefusesKeepsTheOldPrice() {
		long id = openLong();
		broker.then(REJECT);

		h.change(id, null, "99", null, "change-0001");

		OrderChange change = h.changesOf(id).getFirst();
		assertThat(change.getState()).isEqualTo(OrderChange.State.FAILED);
		assertThat(change.getMessage()).isEqualTo("Trigger price is too far");
		assertThat(h.order(id, OrderRole.STOP).getTriggerPrice()).isEqualByComparingTo("98");
		assertThat(h.order(id, OrderRole.STOP).getModifyCount()).isZero();
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("98");
		assertThat(h.eventTypes(id)).contains("CHANGE_FAILED");
	}

	@Test
	void aTimedOutChangeIsLookedUpNeverResent() {
		long placed = openLong();
		broker.then(TIMEOUT_PLACED);
		h.change(placed, null, "99", null, "change-0001");
		OrderChange first = h.changesOf(placed).getFirst();
		assertThat(first.getState()).isEqualTo(OrderChange.State.UNKNOWN);

		h.manager.verifyChange(first.getId());

		assertThat(first.getState()).isEqualTo(OrderChange.State.DONE);
		assertThat(h.plan(placed).getStopPrice()).isEqualByComparingTo("99");
		assertThat(broker.modifies).hasSize(1);
	}

	@Test
	void aLostChangeFailsAfterTheLastLookup() {
		long id = openLong();
		broker.then(TIMEOUT_LOST);
		h.change(id, null, "99", null, "change-0001");
		OrderChange change = h.changesOf(id).getFirst();

		for (int i = 0; i <= OrderManager.LOOKUPS.size(); i++) {
			h.manager.verifyChange(change.getId());
		}

		assertThat(change.getState()).isEqualTo(OrderChange.State.FAILED);
		assertThat(change.getMessage()).contains("still shows the old price");
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("98");
		assertThat(h.order(id, OrderRole.STOP).getModifyCount()).isEqualTo(1); // it may have reached Kite: counted
		assertThat(broker.modifies).hasSize(1);
	}

	@Test
	void anAcceptedChangeIsNotTrustedUntilTheBookShowsIt() {
		long id = openLong();
		broker.changesNotApplied = true;

		h.change(id, null, "99", null, "change-0001");

		OrderChange change = h.changesOf(id).getFirst();
		assertThat(change.getState()).isEqualTo(OrderChange.State.ACCEPTED);
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("98");
		assertThat(h.order(id, OrderRole.STOP).getChangeRequestedAt()).isNotNull();
		assertThat(code(() -> h.change(id, null, "99.5", null, "change-0002"))).isEqualTo("CHANGE_IN_PROGRESS");

		BrokerOrder stop = h.order(id, OrderRole.STOP);
		broker.reprice(stop.getTag(), null, "99");
		broker.resend(stop.getTag()); // the order stream shows it

		assertThat(change.getState()).isEqualTo(OrderChange.State.DONE);
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("99");
	}

	@Test
	void anOrderChangedTwentyFiveTimesIsNotChangedAgain() {
		long id = openLong();
		ReflectionTestUtils.setField(h.order(id, OrderRole.STOP), "modifyCount", broker.profile().maxModifications());

		assertThat(code(() -> h.change(id, null, "99", null, "change-0001"))).isEqualTo("MODIFY_LIMIT");
		assertThat(broker.modifies).isEmpty();
	}

	@Test
	void whatCannotChangeIsRefusedAndNothingIsSent() {
		long open = openLong();
		assertThat(code(() -> h.change(open, "101", null, null, "change-0001"))).isEqualTo("ENTRY_FILLED");
		assertThat(code(() -> h.change(open, null, "98", "104", "change-0002"))).isEqualTo("NOTHING_TO_CHANGE");
		assertThat(code(() -> h.manager.change(TradingHarness.USER, open, PlanPrices.exits(new BigDecimal("99"), null),
				"change-0003", null, plan -> List.of(new Check("STOP_TIGHTER", Layer.CAPITAL, false, "widening")))))
				.isEqualTo("CHANGE_REFUSED");

		h.manager.exit(TradingHarness.USER, open);
		assertThat(code(() -> h.change(open, null, "99", null, "change-0004"))).isEqualTo("NOT_CHANGEABLE");
		assertThat(broker.modifies).isEmpty();
	}

	// ---------------------------------------------------------------- paper

	@Test
	void onPaperTheChangeIsAtOnceAndTheMoneyNoLongerNeededComesBack() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null);
		BigDecimal cashBefore = h.account.getCash();

		h.change(id, "98", "96.5", null, "change-0001");

		assertThat(h.changesOf(id)).singleElement().satisfies(c -> assertThat(c.getState()).isEqualTo(OrderChange.State.DONE));
		assertThat(h.plan(id).getEntryPrice()).isEqualByComparingTo("98");
		assertThat(h.account.getCash()).isEqualByComparingTo(cashBefore.add(new BigDecimal("10"))); // 990 → 980 set aside

		h.price("98");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("98");
		assertThat(h.order(id, OrderRole.STOP).getTriggerPrice()).isEqualByComparingTo("96.5");
	}
}
