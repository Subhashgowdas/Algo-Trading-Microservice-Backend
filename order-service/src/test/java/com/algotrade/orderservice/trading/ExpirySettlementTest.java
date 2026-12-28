package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.EntryChoices;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.charges.ExpirySettlement;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;

/**
 * A future or option still open at expiry is closed by the exchange, not by an order: at the
 * settlement price, with nothing sent, from the snapshot its plan kept; and nothing is sent for it
 * once it has stopped trading.
 */
class ExpirySettlementTest {

	/** The harness's day: contracts expiring today stop trading at 15:30 IST. */
	static final LocalDate TODAY = LocalDate.parse("2026-12-17");
	static final Instant TAKEN = Instant.parse("2026-12-16T04:00:00Z");
	static final String NIFTY_CE = "NFO:NIFTY26D1724100CE";
	static final InstrumentSnapshot CALL = index("CE", "24100");
	static final InstrumentSnapshot FUTURE = new InstrumentSnapshot("ZERODHA", TAKEN, "NIFTY", "FUT", TODAY, null, 75,
			SettlementType.CASH, "NSE:NIFTY 50");
	static final InstrumentSnapshot INFY_CALL = new InstrumentSnapshot("ZERODHA", TAKEN, "INFY", "CE", TODAY,
			new BigDecimal("1500"), 400, SettlementType.PHYSICAL, "NSE:INFY");
	static final SettlementPrice NIFTY_AT_24187 = new SettlementPrice("NSE:NIFTY 50", new BigDecimal("24187.35"), true,
			"Kite day close of NSE:NIFTY 50 on 2026-12-17");

	private final ScriptedBroker broker = new ScriptedBroker();
	private final TradingHarness h = new TradingHarness(broker);

	{
		broker.listener = h.manager;
	}

	static InstrumentSnapshot index(String type, String strike) {
		return new InstrumentSnapshot("ZERODHA", TAKEN, "NIFTY", type, TODAY, new BigDecimal(strike), 75,
				SettlementType.CASH, "NSE:NIFTY 50");
	}

	@AfterEach
	void journalRebuildsTheTables() {
		for (TradePlan plan : h.plans) {
			assertThat(h.journalDifferences(plan.getId())).as("journal replay of plan " + plan.getId()).isEmpty();
		}
	}

	/** An open position of 75 on {@code instrument}, filled at {@code price}. */
	private long open(String instrument, InstrumentSnapshot snapshot, Side side, String price) {
		BigDecimal p = new BigDecimal(price);
		String stop = (side == Side.LONG ? p.subtract(BigDecimal.TEN) : p.add(BigDecimal.TEN)).toPlainString();
		String target = (side == Side.LONG ? p.add(BigDecimal.TEN) : p.subtract(BigDecimal.TEN)).toPlainString();
		long id = h.submitContract(ScriptedBroker.CODE, instrument, snapshot, side, price, stop, target, 75,
				EntryChoices.NONE);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), price);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		return id;
	}

	/** 15:50 IST on the expiry day: the contracts stopped trading at 15:30. */
	private void afterTheClose() {
		h.clock.advance(Duration.ofHours(5).plusMinutes(20));
	}

	@Test
	void theSnapshotIsKeptWithThePlan() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");

		TradePlan plan = h.plan(id);
		assertThat(plan.snapshot()).contains(CALL);
		assertThat(plan.getExpiry()).isEqualTo(TODAY);
		assertThat(plan.getSettlementType()).isEqualTo(SettlementType.CASH);
		assertThat(plan.getSettlementSpot()).isEqualTo("NSE:NIFTY 50");
		assertThat(plan.getSnapshotBroker()).isEqualTo("ZERODHA");
		assertThat(plan.getLotSize()).isEqualTo(75);
	}

	@Test
	void aPlansSnapshotNeverChanges() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");

		assertThatThrownBy(() -> h.plan(id).keep(new PlanFacts(null, null, FUTURE, null, null))).isInstanceOf(IllegalStateException.class);
		assertThat(h.plan(id).snapshot()).contains(CALL);
	}

	@Test
	void anOptionInTheMoneyClosesAtItsIntrinsicValueWithNoOrder() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");
		BrokerOrder stop = h.order(id, OrderRole.STOP);
		BrokerOrder target = h.order(id, OrderRole.TARGET);
		int placed = broker.placed.size();
		afterTheClose();

		assertThat(h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false)).isTrue();

		TradePlan plan = h.plan(id);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(plan.getExitReason()).isEqualTo(ExitReason.EXPIRED);
		assertThat(plan.getExitPrice()).isEqualByComparingTo("87.35"); // 24187.35 − 24100
		assertThat(plan.getRealizedPnl()).isEqualByComparingTo("-948.75"); // (87.35 − 100) × 75
		assertThat(broker.placed).hasSize(placed); // nothing sent to close it
		assertThat(broker.cancels).containsExactlyInAnyOrder(stop.getBrokerOrderId(), target.getBrokerOrderId());
		assertThat(h.eventTypes(id)).contains("EXPIRY_SETTLED", "POSITION_CLOSED");
		verify(h.charges).settle(eq(plan), eq(CALL), eq(NIFTY_AT_24187), eq(SettlementType.CASH),
				eq(new BigDecimal("87.35")), eq(new BigDecimal("-948.75")), eq(false));
	}

	@Test
	void anOptionOutOfTheMoneyExpiresWorthless() {
		long id = open("NFO:NIFTY26D1724300CE", index("CE", "24300"), Side.LONG, "40");
		afterTheClose();

		h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false);

		assertThat(h.plan(id).getExitPrice()).isEqualByComparingTo("0");
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("-3000"); // the premium paid, 40 × 75
	}

	@Test
	void aPutIsWorthTheStrikeLessThePrice() {
		long id = open("NFO:NIFTY26D1724300PE", index("PE", "24300"), Side.SHORT, "90");
		afterTheClose();

		h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false);

		assertThat(h.plan(id).getExitPrice()).isEqualByComparingTo("112.65"); // 24300 − 24187.35
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("-1698.75"); // sold at 90: (90 − 112.65) × 75
	}

	@Test
	void aFutureSettlesAtThePrice() {
		long id = open("NFO:NIFTY26DECFUT", FUTURE, Side.SHORT, "24000");
		afterTheClose();

		h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false);

		assertThat(h.plan(id).getExitPrice()).isEqualByComparingTo("24187.35");
		assertThat(h.plan(id).getRealizedPnl()).isEqualByComparingTo("-14051.25"); // (24000 − 24187.35) × 75
	}

	@Test
	void aStockContractSettlesByDeliveryAsItsSnapshotSays() {
		when(h.charges.settle(any(), any(), any(), eq(SettlementType.PHYSICAL), any(), any(), anyBoolean()))
				.thenReturn(new ChargesService.Settled(null, ExpirySettlement.Outcome.DELIVERED, "Delivered."));
		long id = open("NFO:INFY26D171500CE", INFY_CALL, Side.LONG, "20");
		afterTheClose();
		SettlementPrice infy = new SettlementPrice("NSE:INFY", new BigDecimal("1512.40"), true, "Kite day close");

		h.manager.settle(TradingHarness.USER, id, infy, null, false);

		assertThat(h.plan(id).getExitPrice()).isEqualByComparingTo("12.40");
		assertThat(h.eventTypes(id)).contains("EXPIRY_DELIVERED");
		verify(h.charges).settle(any(), eq(INFY_CALL), eq(infy), eq(SettlementType.PHYSICAL), any(), any(), eq(false));
	}

	@Test
	void aTypedSettlementCannotContradictTheSnapshot() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");
		afterTheClose();
		SettlementPrice typed = SettlementPrice.typed(new BigDecimal("24187.35"));

		assertThatThrownBy(() -> h.manager.settle(TradingHarness.USER, id, typed, true, true))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("CONTRACT_INVALID"))
				.hasMessageContaining("settles in cash");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);

		assertThat(h.manager.settle(TradingHarness.USER, id, typed, false, true)).isTrue();
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CLOSED);
	}

	@Test
	void aPriceThatIsNotVerifiedIsNeverSettledAutomatically() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");
		afterTheClose();
		SettlementPrice lastTick = new SettlementPrice("NSE:NIFTY 50", new BigDecimal("24187.35"), false, "a tick");

		assertThatThrownBy(() -> h.manager.settle(TradingHarness.USER, id, lastTick, null, false))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
	}

	@Test
	void nothingIsSettledWhileTheContractStillTrades() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");

		assertThatThrownBy(() -> h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false))
				.isInstanceOfSatisfying(TradingException.class,
						e -> assertThat(e.getCode()).isEqualTo("CONTRACT_NOT_EXPIRED"));
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
	}

	@Test
	void aPlanSettlesOnce() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");
		afterTheClose();
		h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false);

		assertThat(h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false)).isFalse();
		assertThatThrownBy(() -> h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, true))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("NOT_OPEN"));
	}

	@Test
	void sharesHaveNoContractToSettle() {
		long id = h.submit(ScriptedBroker.CODE, Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");

		assertThat(h.plan(id).snapshot()).isEmpty();
		assertThatThrownBy(() -> h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, true))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("CONTRACT_INVALID"));
	}

	@Test
	void onceTheContractStopsTradingAStopTheBrokerDropsIsNotReplacedByAnExit() {
		long id = open(NIFTY_CE, CALL, Side.LONG, "100");
		afterTheClose();
		int placed = broker.placed.size();

		// the exchange's end of day: the day orders go
		broker.report(h.order(id, OrderRole.STOP).getTag(), OrderStatus.CANCELLED, null);

		assertThat(broker.placed).hasSize(placed);
		assertThat(h.ordersOf(id)).noneMatch(o -> o.getRole() == OrderRole.EXIT);
		assertThat(h.eventTypes(id)).contains("EXPIRY_NO_ORDER");
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);

		h.manager.settle(TradingHarness.USER, id, NIFTY_AT_24187, null, false);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CLOSED);
		assertThat(h.plan(id).getExitReason()).isEqualTo(ExitReason.EXPIRED);
	}

	@Test
	void anEntryStillWaitingWhenItsContractExpiresIsCancelled() {
		long id = h.submitContract(ScriptedBroker.CODE, NIFTY_CE, CALL, Side.LONG, "100", "90", "110", 75,
				EntryChoices.NONE);
		assertThat(h.manager.expireWaiting(TradingHarness.USER, id)).isFalse(); // it still trades

		afterTheClose();

		assertThat(h.manager.expireWaiting(TradingHarness.USER, id)).isTrue();
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.CANCELLED);
		assertThat(h.account.getCash()).isEqualByComparingTo("1000000"); // nothing was set aside on FAKE; nothing lost
	}
}
