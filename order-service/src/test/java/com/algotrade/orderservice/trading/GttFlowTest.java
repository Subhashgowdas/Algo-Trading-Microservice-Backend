package com.algotrade.orderservice.trading;

import static com.algotrade.orderservice.trading.ScriptedBroker.Next.REJECT;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_LOST;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_PLACED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.GttRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * GTTs through the order core, against a broker that keeps them (as Zerodha does): an entry that
 * waits at the broker, and an overnight position's stop and target as one two-leg GTT. Each is
 * stored before it is sent, never re-sent blindly, and when it fires the order it placed is ours by
 * the broker's id. A position is never left without protection.
 */
class GttFlowTest {

	private static final EntryChoices GTT_CNC = new EntryChoices(Product.CNC, Variety.GTT, Validity.DAY, null, null);
	private static final EntryChoices CNC = new EntryChoices(Product.CNC, Variety.REGULAR, Validity.DAY, null, null);
	private static final EntryChoices MIS = new EntryChoices(Product.MIS, Variety.REGULAR, Validity.DAY, null, null);

	private final ScriptedGttBroker broker = new ScriptedGttBroker();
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

	/** A long GTT entry at 100 (stop 98, target 104), judged when the price was 110. */
	private long gttLong() {
		return h.submitAt("110", ScriptedBroker.CODE, Side.LONG, "100", "98", "104", 10, GTT_CNC);
	}

	private void check(GttTrigger gtt) {
		h.manager.checkGtt(gtt.getId());
	}

	/** The entry GTT fires and its order fills at {@code price}: the position is open. */
	private GttTrigger openThroughGtt(long id, String price) {
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		String orderId = broker.fire(entry.getBrokerGttId(), 0);
		check(entry);
		broker.fillById(orderId, price);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		return h.gtt(id, GttTrigger.Role.PROTECT);
	}

	// ---------------------------------------------------------------- the entry as a GTT

	@Test
	void aGttEntryWaitsAtTheBrokerFiresFillsAndIsProtectedByATwoLegGtt() {
		long id = gttLong();

		assertThat(h.ordersOf(id)).isEmpty();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		assertThat(entry.getState()).isEqualTo(GttTrigger.State.ACTIVE);
		GttRequest sent = broker.gttPlaced.getFirst();
		assertThat(sent.lastPrice()).isEqualByComparingTo("110");
		assertThat(sent.legs()).singleElement().satisfies(leg -> {
			assertThat(leg.trigger()).isEqualByComparingTo("100");
			assertThat(leg.limit()).isEqualByComparingTo("100");
			assertThat(leg.side()).isEqualTo(OrderSide.BUY);
			assertThat(leg.quantity()).isEqualTo(10);
		});

		check(entry); // still waiting: nothing changes
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);

		String orderId = broker.fire(entry.getBrokerGttId(), 0);
		check(entry);
		BrokerOrder order = h.order(id, OrderRole.ENTRY);
		assertThat(order.getBrokerOrderId()).isEqualTo(orderId);
		assertThat(order.getGttId()).isEqualTo(entry.getId());
		assertThat(order.getType()).isEqualTo(OrderType.LIMIT);
		assertThat(order.getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(entry.getState()).isEqualTo(GttTrigger.State.TRIGGERED);
		assertThat(entry.getFiredLeg()).isEqualTo(GttTrigger.Leg.ENTRY);

		broker.fillById(orderId, "99.95"); // the broker's update has no tag: known by its id
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("99.95");

		// Held overnight (CNC): one two-leg GTT, no day orders.
		assertThat(h.ordersOf(id)).hasSize(1);
		GttTrigger protect = h.gtt(id, GttTrigger.Role.PROTECT);
		assertThat(protect.getState()).isEqualTo(GttTrigger.State.ACTIVE);
		GttRequest oco = broker.gttPlaced.get(1);
		assertThat(oco.twoLeg()).isTrue();
		assertThat(oco.lastPrice()).isEqualByComparingTo("99.95");
		assertThat(oco.legs().get(0).trigger()).isEqualByComparingTo("98"); // rising order: stop first for a long
		assertThat(oco.legs().get(0).limit()).isEqualByComparingTo("97"); // 1% below the stop, to the tick
		assertThat(oco.legs().get(1).trigger()).isEqualByComparingTo("104");
		assertThat(oco.legs().get(1).limit()).isEqualByComparingTo("104");
		assertThat(oco.legs()).allSatisfy(leg -> assertThat(leg.side()).isEqualTo(OrderSide.SELL));

		// The target leg fires and fills: closed at the target.
		String targetOrder = broker.fire(protect.getBrokerGttId(), 1);
		check(protect);
		assertThat(h.order(id, OrderRole.TARGET).getBrokerOrderId()).isEqualTo(targetOrder);
		broker.fillById(targetOrder, "104");
		TradePlan plan = h.plan(id);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(plan.getExitReason()).isEqualTo(ExitReason.TARGET);
		assertThat(plan.getRealizedPnl()).isEqualByComparingTo("40.50");
	}

	@Test
	void aFillThatArrivesBeforeTheGttIsReadIsStillApplied() {
		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		String orderId = broker.fire(entry.getBrokerGttId(), 0);

		broker.fillById(orderId, "100"); // the stream brings the fill first: an order we do not know yet

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.FILLED);
	}

	/** Fyers does not name the order a GTT placed: a position must not be protected twice, so nothing is guessed. */
	@Test
	void protectionWhoseEndTheBrokerCannotSayIsToldOnceAndNeverPlacedAgain() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		int placed = broker.gttPlaced.size();

		broker.fireUnnamed(protect.getBrokerGttId());
		check(protect);
		assertThat(h.eventTypes(id)).as("once may be the broker being slow").doesNotContain(JournalEvent.GTT_NOT_FOUND.name());
		check(protect);
		check(protect);

		assertThat(h.eventTypes(id)).filteredOn(JournalEvent.GTT_NOT_FOUND.name()::equals).hasSize(1);
		assertThat(protect.getState()).isEqualTo(GttTrigger.State.ACTIVE);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(broker.gttPlaced).hasSize(placed);

		// The order shows after all: the position closes on it.
		String order = broker.fire(protect.getBrokerGttId(), 0);
		check(protect);
		broker.fillById(order, "97.90");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CLOSED);
	}

	@Test
	void aGttWeDeletedThatIsNoLongerListedIsDeleted() {
		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		broker.unlist(entry.getBrokerGttId());

		h.manager.cancel(TradingHarness.USER, id);
		check(entry);

		assertThat(entry.getState()).isEqualTo(GttTrigger.State.DELETED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
	}

	@Test
	void cancellingAWaitingGttEntryDeletesItAtTheBroker() {
		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);

		h.manager.cancel(TradingHarness.USER, id);

		assertThat(broker.gttDeletes).containsExactly(entry.getBrokerGttId());
		assertThat(entry.getState()).isEqualTo(GttTrigger.State.DELETED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
	}

	@Test
	void aKillSwitchDeletesWaitingGttEntries() {
		long id = gttLong();

		ModeContext.run(TradingMode.LIVE, () -> h.manager.cancelWaitingEntries(TradingHarness.USER, null, "test"));

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(broker.gttDeletes).hasSize(1);
	}

	@Test
	void aRefusedGttEntryFailsThePlan() {
		broker.thenGtt(REJECT);

		long id = gttLong();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).contains("Trigger too close");
		assertThat(h.gtt(id, GttTrigger.Role.ENTRY).getState()).isEqualTo(GttTrigger.State.FAILED);
	}

	@Test
	void aGttEntryThatFiresButWhoseOrderIsRefusedFailsThePlan() {
		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		broker.fireRefused(entry.getBrokerGttId(), 0);

		check(entry);

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).contains("Insufficient holdings");
		assertThat(h.ordersOf(id)).isEmpty();
	}

	@Test
	void aGttEntryThatExpiresFailsThePlan() {
		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		broker.end(entry.getBrokerGttId(), "expired");

		check(entry);

		assertThat(entry.getState()).isEqualTo(GttTrigger.State.ENDED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).contains("expired");
	}

	// ---------------------------------------------------------------- no answer: never re-sent

	@Test
	void aGttSendWithNoAnswerIsFoundNotSentAgain() {
		broker.thenGtt(TIMEOUT_PLACED);

		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		assertThat(entry.getState()).isEqualTo(GttTrigger.State.UNKNOWN);

		h.clock.advance(Duration.ofSeconds(2));
		check(entry);

		assertThat(entry.getState()).isEqualTo(GttTrigger.State.ACTIVE);
		assertThat(entry.getBrokerGttId()).isEqualTo("1001");
		assertThat(broker.gttPlaced).hasSize(1);
	}

	@Test
	void aGttSendThatNeverArrivedFailsAfterTheLastLookup() {
		broker.thenGtt(TIMEOUT_LOST);

		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		for (int i = 0; i < OrderManager.LOOKUPS.size(); i++) {
			assertThat(entry.getState()).isEqualTo(GttTrigger.State.UNKNOWN);
			h.clock.advance(Duration.ofSeconds(30));
			check(entry);
		}

		assertThat(entry.getState()).isEqualTo(GttTrigger.State.FAILED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(broker.gttPlaced).hasSize(1);
		assertThat(h.eventTypes(id)).contains("GTT_NOT_FOUND");
	}

	// ---------------------------------------------------------------- protection

	@Test
	void aRegularEntryHeldOvernightIsProtectedByAGtt() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null, CNC);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");

		assertThat(h.gtt(id, GttTrigger.Role.PROTECT).getState()).isEqualTo(GttTrigger.State.ACTIVE);
		assertThat(h.ordersOf(id)).extracting(BrokerOrder::getRole).containsExactly(OrderRole.ENTRY);
	}

	@Test
	void anIntradayPositionKeepsDayOrders() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null, MIS);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");

		assertThat(h.gttsOf(id)).isEmpty();
		assertThat(h.order(id, OrderRole.STOP).getType()).isEqualTo(OrderType.SL_M);
		assertThat(h.order(id, OrderRole.TARGET).getType()).isEqualTo(OrderType.LIMIT);
	}

	@Test
	void aShortsGttHasTheTargetLegFirst() {
		long id = h.submit(ScriptedBroker.CODE, Side.SHORT, EntryType.MARKET, "100", "102", "96", 10, null,
				new EntryChoices(Product.NRML, Variety.REGULAR, Validity.DAY, null, null));
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");

		GttRequest oco = broker.gttPlaced.getFirst();
		assertThat(oco.legs().get(0).trigger()).isEqualByComparingTo("96");
		assertThat(oco.legs().get(1).trigger()).isEqualByComparingTo("102");
		assertThat(oco.legs().get(1).limit()).isEqualByComparingTo("103.05"); // 1% above the stop, to the tick
		assertThat(oco.legs()).allSatisfy(leg -> assertThat(leg.side()).isEqualTo(OrderSide.BUY));
	}

	@Test
	void aRefusedProtectionGttFallsBackToDayOrders() {
		long id = gttLong();
		GttTrigger entry = h.gtt(id, GttTrigger.Role.ENTRY);
		String orderId = broker.fire(entry.getBrokerGttId(), 0);
		check(entry);
		broker.thenGtt(REJECT);

		broker.fillById(orderId, "100");

		assertThat(h.gtt(id, GttTrigger.Role.PROTECT).getState()).isEqualTo(GttTrigger.State.FAILED);
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(h.order(id, OrderRole.TARGET).getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(h.eventTypes(id)).contains("GTT_NOT_PLACED");
	}

	@Test
	void aProtectionGttThatEndsAtTheBrokerIsPlacedAgain() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		broker.end(protect.getBrokerGttId(), "cancelled");

		check(protect);

		assertThat(protect.getState()).isEqualTo(GttTrigger.State.ENDED);
		List<GttTrigger> protects = h.gttsOf(id).stream().filter(g -> g.getRole() == GttTrigger.Role.PROTECT).toList();
		assertThat(protects).hasSize(2);
		assertThat(protects.getLast().getState()).isEqualTo(GttTrigger.State.ACTIVE);
		assertThat(h.eventTypes(id)).contains("GTT_ENDED");
	}

	@Test
	void aStopLegWhoseOrderIsRefusedClosesAtMarket() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		broker.fireRefused(protect.getBrokerGttId(), 0);

		check(protect);

		TradePlan plan = h.plan(id);
		assertThat(plan.isExitRequested()).isTrue();
		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(exit.getType()).isEqualTo(OrderType.MARKET);
		broker.fill(exit.getTag(), "97.50");
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.NO_STOP);
	}

	@Test
	void aStopLegOrderThatDoesNotFillInTimeIsReplacedByAMarketExit() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		broker.fire(protect.getBrokerGttId(), 0); // the price gapped below the stop's limit: it sits unfilled
		check(protect);
		BrokerOrder stop = h.order(id, OrderRole.STOP);
		assertThat(stop.getStatus()).isEqualTo(OrderStatus.OPEN);

		h.clock.advance(Duration.ofSeconds(31));
		h.manager.overdue(stop.getId());

		assertThat(stop.getStatus()).isEqualTo(OrderStatus.CANCELLED);
		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		broker.fill(exit.getTag(), "95");
		TradePlan plan = h.plan(id);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(plan.getExitReason()).isEqualTo(ExitReason.STOP);
		assertThat(h.eventTypes(id)).contains("STOP_UNFILLED");
	}

	// ---------------------------------------------------------------- exits and changes

	@Test
	void anExitDeletesTheGttBeforeTheMarketOrderGoes() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");

		h.manager.exit(TradingHarness.USER, id);

		assertThat(broker.gttDeletes).containsExactly(protect.getBrokerGttId());
		assertThat(protect.getState()).isEqualTo(GttTrigger.State.DELETED);
		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		broker.fill(exit.getTag(), "101");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.MANUAL);
	}

	@Test
	void anExitWaitsWhileTheGttDeleteIsUnconfirmed() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		broker.gttLookupsFail = false;
		broker.fire(protect.getBrokerGttId(), 1); // fired a moment before our delete: the delete is refused
		String targetOrder = broker.gtts.get(protect.getBrokerGttId()).orderId;

		h.manager.exit(TradingHarness.USER, id);

		// The target's order is cancelled, then the exit goes: never two closing orders at once.
		assertThat(h.order(id, OrderRole.TARGET).getBrokerOrderId()).isEqualTo(targetOrder);
		assertThat(h.order(id, OrderRole.TARGET).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(h.order(id, OrderRole.EXIT).getStatus()).isEqualTo(OrderStatus.OPEN);
	}

	@Test
	void anOpenPositionsStopChangesThroughItsGtt() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");

		h.change(id, null, "99", null, "k1");

		GttRequest changed = broker.gttModified.getFirst();
		assertThat(changed.legs().get(0).trigger()).isEqualByComparingTo("99");
		assertThat(changed.legs().get(0).limit()).isEqualByComparingTo("98.0"); // 99 × 0.99 = 98.01, down to the tick
		assertThat(changed.legs().get(1).trigger()).isEqualByComparingTo("104");
		assertThat(protect.getTriggerPrice()).isEqualByComparingTo("99");
		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("99");
		assertThat(h.plan(id).getRiskAmount()).isEqualByComparingTo("10.00");
	}

	@Test
	void aRefusedGttChangeKeepsThePlansPrices() {
		long id = gttLong();
		openThroughGtt(id, "100");
		broker.thenGtt(REJECT);

		h.change(id, null, "99", null, "k1");

		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("98");
		assertThat(h.eventTypes(id)).contains("CHANGE_FAILED");
	}

	@Test
	void aWaitingGttEntryChangesItsTrigger() {
		long id = gttLong();

		h.change(id, "99", null, null, "k1");

		assertThat(broker.gttModified.getFirst().legs().getFirst().trigger()).isEqualByComparingTo("99");
		assertThat(h.plan(id).getEntryPrice()).isEqualByComparingTo("99");
		assertThat(h.gtt(id, GttTrigger.Role.ENTRY).getLimitPrice()).isEqualByComparingTo("99");
	}

	@Test
	void pricesChangedAtTheBrokerAreFollowed() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		ScriptedGttBroker.Gtt atBroker = broker.gtts.get(protect.getBrokerGttId());
		atBroker.request = new GttRequest(TradingHarness.USER, "NSE:INFY", new BigDecimal("100"), List.of(
				new GttRequest.Leg(new BigDecimal("99"), OrderSide.SELL, 10, Product.CNC, new BigDecimal("98")),
				new GttRequest.Leg(new BigDecimal("104"), OrderSide.SELL, 10, Product.CNC, new BigDecimal("104"))));

		check(protect);

		assertThat(h.plan(id).getStopPrice()).isEqualByComparingTo("99");
		assertThat(h.eventTypes(id)).contains("GTT_PRICES_DIFFER");
	}

	@Test
	void aFiredGttCannotBeChanged() {
		long id = gttLong();
		GttTrigger protect = openThroughGtt(id, "100");
		broker.fire(protect.getBrokerGttId(), 0);
		check(protect);

		assertThatThrownBy(() -> h.change(id, null, "99", null, "k1"))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("GTT_FIRED"));
	}

	@Test
	void theStopLimitIsRoundedAwayFromTheMarket() {
		assertThat(ProtectedPrice.beyond(new BigDecimal("98"), OrderSide.SELL, BigDecimal.ONE, new BigDecimal("0.05")))
				.isEqualByComparingTo("97");
		assertThat(ProtectedPrice.beyond(new BigDecimal("102"), OrderSide.BUY, BigDecimal.ONE, new BigDecimal("0.05")))
				.isEqualByComparingTo("103.05");
		assertThat(ProtectedPrice.beyond(new BigDecimal("1234.5"), OrderSide.SELL, new BigDecimal("0.5"),
				new BigDecimal("0.10"))).isEqualByComparingTo("1228.3"); // 1228.3275 down to 0.10
		assertThat(ProtectedPrice.beyond(new BigDecimal("50"), OrderSide.SELL, BigDecimal.ONE, null))
				.isEqualByComparingTo("49.5"); // no tick known: 0.05
	}
}
