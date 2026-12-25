package com.algotrade.orderservice.paper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.charges.ChargeAdjustment;
import com.algotrade.orderservice.charges.ChargesService;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.BrokerOrder;
import com.algotrade.orderservice.trading.OrderRole;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.orderservice.trading.TradePlan;
import com.algotrade.orderservice.trading.TradingHarness;

/** Paper pays the same charges a live trade would, and fills a market order with the slippage it is set to. */
class PaperChargesFlowTest {

	private final TradingHarness h = new TradingHarness();

	@Test
	void eachFillsChargesComeOffTheCashAndShowInTheNetProfit() {
		when(h.charges.record(any(), any())).thenAnswer(call -> {
			var order = (com.algotrade.orderservice.trading.BrokerOrder) call.getArgument(0);
			return recorded(order.getRole() == OrderRole.ENTRY ? "30.34" : "52.63");
		});
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);

		assertThat(h.plan(id).getCharges()).isEqualByComparingTo("30.34");
		assertThat(h.account.getCash()).isEqualByComparingTo("989969.66"); // 10,000 blocked, 30.34 paid

		h.price("104.5");

		TradePlan plan = h.plan(id);
		assertThat(plan.getRealizedPnl()).isEqualByComparingTo("400");
		assertThat(plan.getCharges()).isEqualByComparingTo("82.97");
		assertThat(plan.getNetPnl()).isEqualByComparingTo("317.03");
		assertThat(h.account.getCash()).isEqualByComparingTo("1000317.03");
		assertThat(h.eventTypes(id)).filteredOn("CHARGES"::equals).hasSize(2);
		assertThat(h.journalDifferences(id)).isEmpty();
	}

	@Test
	void aFillWhoseChargesAreUnknownLeavesThePlansChargesUnknown() {
		when(h.charges.record(any(), any())).thenAnswer(call -> {
			var order = (com.algotrade.orderservice.trading.BrokerOrder) call.getArgument(0);
			return recorded(order.getRole() == OrderRole.ENTRY ? null : "52.63");
		});
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);
		h.price("104.5");

		TradePlan plan = h.plan(id);
		assertThat(plan.getCharges()).isNull();
		assertThat(plan.getNetPnl()).isNull();
		assertThat(h.account.getCash()).isEqualByComparingTo("1000347.37"); // the known 52.63 is still paid
	}

	@Test
	void aMarketEntryFillsWorseByTheSlippage() {
		h.account.slippage(new BigDecimal("0.1"), h.clock.instant());
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);

		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("100.10");

		h.price("104.5");
		assertThat(h.plan(id).getExitPrice()).isEqualByComparingTo("104"); // the target is a limit: no slippage
	}

	@Test
	void slippageIsOffByDefault() {
		h.price("100");
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);

		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("100");
	}

	private static ChargesService.Recorded recorded(String total, ChargeAdjustment... adjustments) {
		return new ChargesService.Recorded(total == null ? null : new BigDecimal(total), List.of(adjustments));
	}

	private static ChargeAdjustment adjustment(long planId, String total) {
		ChargeAdjustment a = mock(ChargeAdjustment.class);
		when(a.getPlanId()).thenReturn(planId);
		when(a.getTotal()).thenReturn(new BigDecimal(total));
		when(a.getNote()).thenReturn("10 bought were sold the same day: intraday, not delivery.");
		return a;
	}

	@Test
	void aCorrectionOfTheEntryFillComesOffThePlansChargesAndBackIntoTheCash() {
		h.price("100");
		when(h.charges.record(any(), any())).thenReturn(recorded("17.83"));
		long id = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 100, null);
		ChargeAdjustment back = adjustment(id, "-11.50"); // the exit meets the entry: intraday after all
		when(h.charges.record(any(), any())).thenReturn(recorded("9.82", back));
		h.price("104.5");

		TradePlan plan = h.plan(id);
		assertThat(plan.getCharges()).isEqualByComparingTo("16.15"); // 17.83 + 9.82 - 11.50
		assertThat(plan.getNetPnl()).isEqualByComparingTo("383.85");
		assertThat(h.account.getCash()).isEqualByComparingTo("1000383.85");
		assertThat(h.eventTypes(id)).containsSubsequence("CHARGES", "CHARGES", "CHARGES_ADJUSTED");
		assertThat(h.journalDifferences(id)).isEmpty();
	}

	@Test
	void aCorrectionGoesToThePlanWhoseFillItCorrects() {
		h.price("100");
		long first = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);
		ChargeAdjustment toFirst = adjustment(first, "-3.00");
		when(h.charges.record(any(), any())).thenReturn(recorded("5.00", toFirst));
		long second = h.submit("PAPER", Side.LONG, EntryType.MARKET, "100", "98", "104", 10, null);

		assertThat(h.plan(first).getCharges()).isEqualByComparingTo("-3.00"); // its own fill was 0 here
		assertThat(h.plan(second).getCharges()).isEqualByComparingTo("5.00");
		assertThat(h.eventTypes(first)).contains("CHARGES_ADJUSTED");
		assertThat(h.eventTypes(second)).doesNotContain("CHARGES_ADJUSTED");
		assertThat(h.account.getCash()).isEqualByComparingTo("997998.00"); // 2 x 1,000 blocked, -5 +3
	}

	// ---------------------------------------------------------------- one order

	private static final Instant NOW = Instant.parse("2026-12-23T05:00:00Z");

	private static PaperOrder order(OrderSide side, OrderType type, String limit, String trigger) {
		return PaperOrder.of(new OrderRequest(7, "T-1", "NSE:INFY", side, type, 10,
				limit == null ? null : new BigDecimal(limit), trigger == null ? null : new BigDecimal(trigger)), NOW);
	}

	@Test
	void aMarketBuyFillsHigherToThePaisaAndASellLower() {
		PaperOrder buy = order(OrderSide.BUY, OrderType.MARKET, null, null);
		PaperOrder sell = order(OrderSide.SELL, OrderType.MARKET, null, null);

		assertThat(buy.fillOn(new BigDecimal("1234.55"), new BigDecimal("0.05"), NOW)).isTrue();
		assertThat(sell.fillOn(new BigDecimal("1234.55"), new BigDecimal("0.05"), NOW)).isTrue();

		assertThat(buy.getFillPrice()).isEqualByComparingTo("1235.17"); // +0.617275, rounded up
		assertThat(sell.getFillPrice()).isEqualByComparingTo("1233.93"); // -0.617275, rounded down
		assertThat(buy.getMarketPrice()).isEqualByComparingTo("1234.55");
	}

	@Test
	void aStopMarketSlipsAndALimitNever() {
		PaperOrder stop = order(OrderSide.SELL, OrderType.SL_M, null, "980");
		PaperOrder limit = order(OrderSide.BUY, OrderType.LIMIT, "1000", null);

		assertThat(stop.fillOn(new BigDecimal("979"), new BigDecimal("1"), NOW)).isTrue();
		assertThat(limit.fillOn(new BigDecimal("999"), new BigDecimal("1"), NOW)).isTrue();

		assertThat(stop.getFillPrice()).isEqualByComparingTo("969.21");
		assertThat(limit.getFillPrice()).isEqualByComparingTo("1000");
	}

	@Test
	void anOrderNotReachedDoesNotFill() {
		PaperOrder limit = order(OrderSide.BUY, OrderType.LIMIT, "1000", null);

		assertThat(limit.fillOn(new BigDecimal("1001"), new BigDecimal("1"), NOW)).isFalse();
		assertThat(limit.getFillPrice()).isNull();
	}
}
