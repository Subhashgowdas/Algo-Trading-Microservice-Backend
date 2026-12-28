package com.algotrade.orderservice.trading;

import static com.algotrade.orderservice.trading.ScriptedBroker.Next.ACCEPT;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.REJECT;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.THROW;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_LOST;
import static com.algotrade.orderservice.trading.ScriptedBroker.Next.TIMEOUT_PLACED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.discipline.Check;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Layer;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * The order core's gate, against a broker that times out, refuses, answers late or twice:
 * a duplicate key gives one order; a timeout gives Unknown, never a resend; a crash after the send
 * recovers by tag; illegal moves are refused; a position is never left without its stop; exits
 * pass while entries are locked; and the journal alone rebuilds every plan and order.
 */
class OrderManagerTest {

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

	private long marketLong() {
		return h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);
	}

	// ---------------------------------------------------------------- the happy path

	@Test
	void anEntryFillPlacesTheStopAndTargetAndTheTargetClosesIt() {
		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		assertThat(entry.getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(entry.getBrokerOrderId()).isEqualTo("B1");

		broker.fill(entry.getTag(), "100.10");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		BrokerOrder stop = h.order(id, OrderRole.STOP);
		BrokerOrder target = h.order(id, OrderRole.TARGET);
		assertThat(stop.getType()).isEqualTo(OrderType.SL_M);
		assertThat(stop.getTriggerPrice()).isEqualByComparingTo("98");
		assertThat(target.getLimitPrice()).isEqualByComparingTo("104");
		assertThat(List.of(stop.getStatus(), target.getStatus())).containsOnly(OrderStatus.OPEN);

		broker.fill(target.getTag(), "104");

		TradePlan plan = h.plan(id);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(plan.getExitReason()).isEqualTo(ExitReason.TARGET);
		assertThat(plan.getRealizedPnl()).isEqualByComparingTo("39"); // (104 − 100.10) × 10
		assertThat(stop.getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(broker.cancels).containsExactly(stop.getBrokerOrderId());
	}

	// ---------------------------------------------------------------- product, variety, validity

	@Test
	void theEntryIsPlacedAsChosenAndItsStopAndTargetAsRegularOrdersOfTheSameProduct() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null,
				new EntryChoices(Product.MTF, Variety.ICEBERG, Validity.TTL, 30, 2));

		assertThat(broker.placed.get(0).options())
				.isEqualTo(new OrderOptions(Variety.ICEBERG, Product.MTF, Validity.TTL, 30, null, 2));
		assertThat(h.order(id, OrderRole.ENTRY).getVariety()).isEqualTo(Variety.ICEBERG);

		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "99");

		assertThat(broker.placed).hasSize(3);
		assertThat(broker.placed.subList(1, 3)).extracting(OrderRequest::options)
				.containsOnly(OrderOptions.regular(Product.MTF));
		assertThat(h.order(id, OrderRole.STOP).options()).isEqualTo(OrderOptions.regular(Product.MTF));
	}

	@Test
	void anAfterMarketEntryIsCancelledAsAfterMarket() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null,
				new EntryChoices(null, Variety.AMO, null, null, null));
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		String statusBefore = entry.getBrokerStatus(); // the cancel changes it

		h.manager.cancel(TradingHarness.USER, id);

		assertThat(broker.cancelRequests).singleElement().satisfies(request -> {
			assertThat(request.brokerOrderId()).isEqualTo(entry.getBrokerOrderId());
			assertThat(request.variety()).isEqualTo(Variety.AMO);
			assertThat(request.brokerStatus()).isEqualTo(statusBefore);
		});
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
	}

	// ---------------------------------------------------------------- duplicates

	@Test
	void theSameKeyTwiceGivesOneOrder() {
		long first = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, "ticket-0001");
		long again = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, "ticket-0001");

		assertThat(again).isEqualTo(first);
		assertThat(h.plans).hasSize(1);
		assertThat(broker.placed).hasSize(1);
	}

	@Test
	void aRepeatedFillIsAppliedOnce() {
		long id = marketLong();
		String tag = h.order(id, OrderRole.ENTRY).getTag();

		broker.fill(tag, "100");
		broker.resend(tag);
		broker.resend(tag);

		assertThat(h.ordersOf(id)).hasSize(3); // entry, stop, target: not two of each
		assertThat(h.eventTypes(id)).containsOnlyOnce("POSITION_OPENED");
	}

	// ---------------------------------------------------------------- timeouts and lookups

	@Test
	void aTimeoutIsUnknownNeverAResendAndTheLookupFindsIt() {
		broker.then(TIMEOUT_PLACED);
		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.UNKNOWN);
		assertThat(entry.getNextLookupAt()).isEqualTo(entry.getSentAt().plusSeconds(2));
		assertThat(broker.placed).hasSize(1);

		h.manager.lookup(entry.getId(), false);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(entry.getBrokerOrderId()).isEqualTo("B1");
		assertThat(entry.getNextLookupAt()).isNull();
		assertThat(broker.placed).hasSize(1);
	}

	@Test
	void anUnknownOrderNotFoundAtTheLastLookupNeverArrived() {
		broker.then(TIMEOUT_LOST);
		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);

		for (int i = 1; i < OrderManager.LOOKUPS.size(); i++) {
			h.manager.lookup(entry.getId(), false);
			assertThat(entry.getStatus()).as("after lookup " + i).isEqualTo(OrderStatus.UNKNOWN);
			assertThat(entry.getNextLookupAt()).isEqualTo(entry.getSentAt().plus(OrderManager.LOOKUPS.get(i)));
		}
		h.manager.lookup(entry.getId(), false);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.REJECTED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).contains("never arrived");
		assertThat(broker.placed).hasSize(1); // still never sent twice
	}

	@Test
	void anAdapterThatThrowsIsUnknownNotAFailure() {
		broker.then(THROW);
		long id = marketLong();

		assertThat(h.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.UNKNOWN);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
	}

	@Test
	void anUnreachableBrokerKeepsTheOrderUnknownAndTriesAgainLater() {
		broker.then(TIMEOUT_PLACED);
		long id = marketLong();
		BrokerOrder entry = h.order(id, OrderRole.ENTRY);
		broker.lookupsFail = true;
		h.clock.advance(java.time.Duration.ofSeconds(90));

		h.manager.lookup(entry.getId(), false);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.UNKNOWN);
		assertThat(entry.getNextLookupAt()).isEqualTo(h.clock.instant().plus(OrderManager.LOOKUP_RETRY));
		assertThat(h.eventTypes(id)).contains("LOOKUP_FAILED");
	}

	// ---------------------------------------------------------------- crash recovery

	@Test
	void aCrashAfterTheSendIsRecoveredByTag() {
		// What a crash leaves: the order stored as PENDING_SEND, and the broker holding it.
		TradePlan plan = acceptedPlan();
		BrokerOrder entry = pendingEntry(plan);
		broker.book.put(entry.getTag(), new com.algotrade.orderservice.broker.model.BrokerOrderReport("B9", entry.getTag(),
				OrderStatus.FILLED, new BigDecimal("100.5"), "COMPLETE", null));

		h.manager.lookup(entry.getId(), true);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.FILLED);
		assertThat(entry.getBrokerOrderId()).isEqualTo("B9");
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.order(plan.getId(), OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(broker.placed).extracting(r -> r.tag()).doesNotContain(entry.getTag()); // the entry was not sent again
	}

	@Test
	void aCrashBeforeTheSendFailsTheEntryWithoutSendingIt() {
		TradePlan plan = acceptedPlan();
		BrokerOrder entry = pendingEntry(plan);

		h.manager.lookup(entry.getId(), true);

		assertThat(entry.getStatus()).isEqualTo(OrderStatus.REJECTED);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(broker.placed).isEmpty();
	}

	@Test
	void aStopThatNeverArrivedIsSentAgain() {
		long id = marketLong();
		broker.then(TIMEOUT_LOST, ACCEPT); // the stop is lost, the target arrives
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		BrokerOrder lostStop = h.order(id, OrderRole.STOP);

		h.manager.lookup(lostStop.getId(), true);

		assertThat(lostStop.getStatus()).isEqualTo(OrderStatus.REJECTED);
		BrokerOrder newStop = h.order(id, OrderRole.STOP);
		assertThat(newStop.getId()).isNotEqualTo(lostStop.getId());
		assertThat(newStop.getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(newStop.getTag()).isNotEqualTo(lostStop.getTag());
	}

	// ---------------------------------------------------------------- illegal moves and late updates

	@Test
	void aLateFillOfACancelledOrderIsRefusedAndAlerted() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null);
		String tag = h.order(id, OrderRole.ENTRY).getTag();
		h.manager.cancel(TradingHarness.USER, id);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);

		broker.report(tag, OrderStatus.FILLED, "99");

		assertThat(h.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(h.eventTypes(id)).contains("UPDATE_REFUSED");
	}

	@Test
	void anOpenReportAfterTheFillDoesNotReopenIt() {
		long id = marketLong();
		String tag = h.order(id, OrderRole.ENTRY).getTag();
		broker.fill(tag, "100");

		broker.report(tag, OrderStatus.OPEN, null);

		assertThat(h.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.FILLED);
		assertThat(h.eventTypes(id)).contains("UPDATE_REFUSED");
	}

	@Test
	void theFillCanArriveBeforeTheBrokersAnswer() {
		// Paper and live streams both can report a fill while place() is still returning.
		ScriptedBroker eager = new ScriptedBroker() {
			@Override
			public com.algotrade.orderservice.broker.model.SendResult place(com.algotrade.orderservice.broker.model.OrderRequest r) {
				var result = super.place(r);
				if (r.side() == OrderSide.BUY) {
					fill(r.tag(), "100");
				}
				return result;
			}
		};
		TradingHarness local = new TradingHarness(eager);
		eager.listener = local.manager;

		long id = local.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);

		assertThat(local.order(id, OrderRole.ENTRY).getStatus()).isEqualTo(OrderStatus.FILLED);
		assertThat(local.order(id, OrderRole.ENTRY).getBrokerOrderId()).isEqualTo("B1");
		assertThat(local.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(local.journalDifferences(id)).isEmpty();
	}

	// ---------------------------------------------------------------- never unprotected

	@Test
	void aRefusedStopClosesThePositionAtMarket() {
		long id = marketLong();
		broker.then(REJECT); // the stop
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");

		assertThat(h.plan(id).isExitRequested()).isTrue();
		assertThat(h.order(id, OrderRole.TARGET).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		// The target was cancelled before it went out: entry, stop and exit were sent, nothing else.
		assertThat(broker.placed).extracting(r -> r.type()).containsExactly(OrderType.MARKET, OrderType.SL_M,
				OrderType.MARKET);
		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(exit.getType()).isEqualTo(OrderType.MARKET);
		assertThat(exit.getSide()).isEqualTo(OrderSide.SELL);

		broker.fill(exit.getTag(), "99.80");

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.NO_STOP);
		assertThat(h.eventTypes(id)).contains("STOP_REJECTED");
	}

	@Test
	void aRefusedExitPutsTheStopBack() {
		long id = marketLong();
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		broker.then(REJECT); // the exit
		h.manager.exit(TradingHarness.USER, id);

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).isExitRequested()).isFalse();
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.OPEN);
		assertThat(h.eventTypes(id)).contains("EXIT_FAILED");
	}

	// ---------------------------------------------------------------- exits, cancels, kill switch

	@Test
	void aManualExitCancelsStopAndTargetBeforeSelling() {
		long id = marketLong();
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");

		h.manager.exit(TradingHarness.USER, id);

		BrokerOrder exit = h.order(id, OrderRole.EXIT);
		assertThat(h.order(id, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		assertThat(h.order(id, OrderRole.TARGET).getStatus()).isEqualTo(OrderStatus.CANCELLED);
		broker.fill(exit.getTag(), "101");
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.MANUAL);
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("10");

		assertThatThrownBy(() -> h.manager.exit(TradingHarness.USER, id)).isInstanceOf(TradingException.class)
				.hasFieldOrPropertyWithValue("code", "NOT_OPEN");
	}

	@Test
	void anExitWaitsWhileACancelIsUnconfirmed() {
		long id = marketLong();
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		broker.cancelsTimeOut = true;

		h.manager.exit(TradingHarness.USER, id);

		assertThat(h.ordersOf(id)).noneMatch(o -> o.getRole() == OrderRole.EXIT); // the stop could still fill
		assertThat(h.order(id, OrderRole.STOP).getCancelRequestedAt()).isNotNull();

		// The reconciler asks: the stop is still open at the broker, so the cancel is sent again.
		broker.cancelsTimeOut = false;
		h.manager.lookup(h.order(id, OrderRole.STOP).getId(), false);
		h.manager.lookup(h.order(id, OrderRole.TARGET).getId(), false);

		assertThat(h.order(id, OrderRole.EXIT).getStatus()).isEqualTo(OrderStatus.OPEN);
	}

	@Test
	void theKillSwitchCancelsWaitingEntriesButNotPositions() {
		long waiting = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.LIMIT, "99", "97", "105", 10, null);
		long open = marketLong();
		broker.fill(h.order(open, OrderRole.ENTRY).getTag(), "100");

		int cancelled = ModeContext.call(TradingMode.LIVE,
				() -> h.manager.cancelWaitingEntries(TradingHarness.USER, null, "too many losses"));

		assertThat(cancelled).isEqualTo(1);
		assertThat(h.plan(waiting).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(h.plan(open).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.order(open, OrderRole.STOP).getStatus()).isEqualTo(OrderStatus.OPEN);
	}

	@Test
	void exitsPassWhileEntriesAreLocked() {
		long open = marketLong();
		broker.fill(h.order(open, OrderRole.ENTRY).getTag(), "100");

		// Locked: the engine refuses every new entry (kill switch on, loss limit used up).
		long refused = h.manager.submit(TradingHarness.USER, request(), null, a -> new Decision(false, 0, null,
				BigDecimal.ZERO, List.of(new Check("KILL_SWITCH", Layer.SAFETY, false, "Kill switch is on"))));
		h.manager.exit(TradingHarness.USER, open);
		broker.fill(h.order(open, OrderRole.EXIT).getTag(), "99");

		assertThat(h.plan(refused).getStatus()).isEqualTo(PlanStatus.REJECTED);
		assertThat(h.ordersOf(refused)).isEmpty();
		assertThat(h.plan(open).getStatus()).isEqualTo(PlanStatus.CLOSED);
	}

	@Test
	void aRefusedEntryFailsThePlan() {
		broker.then(REJECT);
		long id = marketLong();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.FAILED);
		assertThat(h.plan(id).getStatusMessage()).isEqualTo("Insufficient margin");
	}

	@Test
	void nothingIsPlacedWhileRecoveryRuns() {
		TradingHarness starting = new TradingHarness(broker);
		// as just after a restart: recovery has not marked the work ready yet
		org.springframework.test.util.ReflectionTestUtils.setField(
				org.springframework.test.util.ReflectionTestUtils.getField(starting.manager, "work"), "ready", false);

		assertThatThrownBy(() -> starting.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104",
				10, null)).isInstanceOf(TradingException.class).hasFieldOrPropertyWithValue("code", "STARTING");
	}

	// ---------------------------------------------------------------- helpers

	private static PlanRequest request() {
		return new PlanRequest(ScriptedBroker.CODE, "NSE:INFY", Side.LONG, EntryType.MARKET, null, new BigDecimal("98"),
				new BigDecimal("104"), 10);
	}

	private TradePlan acceptedPlan() {
		TradePlan plan = TradePlan.decided(TradingHarness.USER, request(),
				new Decision(true, 10, new BigDecimal("100"), new BigDecimal("20"), List.of()), h.clock.instant());
		h.plans.add(plan);
		org.springframework.test.util.ReflectionTestUtils.setField(plan, "id", 900L);
		h.events.add(new OrderEvent(plan.getUserId(), plan.getId(), null, "PLAN_ACCEPTED", "", plan.getStatus(), null,
				null, Instant.now()));
		return plan;
	}

	private BrokerOrder pendingEntry(TradePlan plan) {
		BrokerOrder entry = BrokerOrder.pending(plan, OrderRole.ENTRY, OrderSide.BUY, OrderType.MARKET, plan.getQuantity(), null, null,
				plan.entryOptions(), h.clock.instant());
		org.springframework.test.util.ReflectionTestUtils.setField(entry, "id", 901L);
		h.orders.add(entry);
		h.events.add(new OrderEvent(plan.getUserId(), plan.getId(), entry.getId(), "ORDER_CREATED", "", null,
				entry.getStatus(), null, Instant.now()));
		return entry;
	}
}
