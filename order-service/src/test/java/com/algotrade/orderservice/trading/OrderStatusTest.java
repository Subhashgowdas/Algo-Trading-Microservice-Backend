package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Decision;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.PlanPrices;
import com.algotrade.orderservice.discipline.PlanRequest;
import com.algotrade.orderservice.discipline.Side;

/** Every state move not in the diagram is refused, for orders and for plans. */
class OrderStatusTest {

	private static final Instant NOW = Instant.parse("2026-12-17T05:00:00Z");

	@Test
	void finalOrdersNeverMove() {
		for (OrderStatus done : EnumSet.of(OrderStatus.FILLED, OrderStatus.CANCELLED, OrderStatus.REJECTED)) {
			assertThat(done.isFinal()).isTrue();
			for (OrderStatus next : OrderStatus.values()) {
				assertThat(done.canMoveTo(next)).as(done + " → " + next).isFalse();
			}
		}
	}

	@Test
	void theAllowedOrderMovesAreExactlyTheDiagram() {
		int allowed = 0;
		for (OrderStatus from : OrderStatus.values()) {
			for (OrderStatus to : OrderStatus.values()) {
				if (from.canMoveTo(to)) {
					allowed++;
				}
			}
		}
		assertThat(allowed).isEqualTo(5 + 4 + 2); // PENDING_SEND: 5, UNKNOWN: 4, OPEN: 2
		assertThat(OrderStatus.OPEN.canMoveTo(OrderStatus.UNKNOWN)).isFalse();
		assertThat(OrderStatus.OPEN.canMoveTo(OrderStatus.REJECTED)).isFalse();
		assertThat(OrderStatus.UNKNOWN.canMoveTo(OrderStatus.PENDING_SEND)).isFalse();
	}

	@Test
	void anOrderRefusesAnIllegalMoveAndChangesNothing() {
		BrokerOrder order = BrokerOrder.pending(plan(), OrderRole.ENTRY, OrderSide.BUY, OrderType.MARKET, 10, null, null,
				com.algotrade.orderservice.broker.model.OrderOptions.regular(com.algotrade.orderservice.broker.model.Product.CNC), NOW);
		assertThat(order.moveTo(OrderStatus.FILLED, new BigDecimal("100"), "COMPLETE", null, NOW)).isTrue();

		assertThat(order.moveTo(OrderStatus.OPEN, null, "OPEN", "late", NOW)).isFalse();
		assertThat(order.moveTo(OrderStatus.CANCELLED, null, null, null, NOW)).isFalse();

		assertThat(order.getStatus()).isEqualTo(OrderStatus.FILLED);
		assertThat(order.getBrokerStatus()).isEqualTo("COMPLETE");
		assertThat(order.getFillPrice()).isEqualByComparingTo("100");
	}

	@Test
	void tagsAreValidKiteTagsAndDiffer() {
		String a = BrokerOrder.newTag();
		String b = BrokerOrder.newTag();
		assertThat(a).matches("AT[0-9A-Z]{12}").isNotEqualTo(b);
	}

	@Test
	void plansRefuseIllegalMoves() {
		TradePlan plan = plan();
		plan.cancel(NOW);

		assertThatThrownBy(() -> plan.entryFilled(new BigDecimal("100"), NOW)).isInstanceOf(TradingException.class)
				.hasFieldOrPropertyWithValue("code", "PLAN_STATE");
		assertThatThrownBy(() -> plan.close(new BigDecimal("100"), ExitReason.MANUAL, NOW))
				.isInstanceOf(TradingException.class);
		assertThatThrownBy(() -> plan.failed("x", NOW)).isInstanceOf(TradingException.class);
		assertThat(plan.getStatus()).isEqualTo(PlanStatus.CANCELLED);
	}

	@Test
	void aRejectedPlanCannotStart() {
		TradePlan rejected = TradePlan.decided(7, request(),
				new Decision(false, 0, null, BigDecimal.ZERO, List.of()), NOW);

		assertThatThrownBy(() -> rejected.entryFilled(new BigDecimal("100"), NOW)).isInstanceOf(TradingException.class);
		assertThatThrownBy(() -> rejected.requestExit(ExitReason.MANUAL, NOW)).isInstanceOf(TradingException.class)
				.hasFieldOrPropertyWithValue("code", "NOT_OPEN");
	}

	@Test
	void aMultipliedPlanSetsAsideRisksAndClosesOnItsUnits() {
		TradePlan crude = TradePlan.decided(7, request(), new Decision(true, 2, new BigDecimal("100"),
				new BigDecimal("400"), List.of(), new BigDecimal("100")), NOW);

		assertThat(crude.getMultiplier()).isEqualByComparingTo("100");
		assertThat(crude.getBlockedAmount()).isEqualByComparingTo("20000.00"); // 100 x 2 x 100
		crude.entryFilled(new BigDecimal("100"), NOW);
		crude.changePrices(PlanPrices.exits(new BigDecimal("99"), null), NOW);
		assertThat(crude.getRiskAmount()).isEqualByComparingTo("200.00"); // 1 x 2 x 100
		assertThat(crude.close(new BigDecimal("103"), ExitReason.TARGET, NOW)).isEqualByComparingTo("600.00");
	}

	private static TradePlan plan() {
		TradePlan plan = TradePlan.decided(7, request(), new Decision(true, 10, new BigDecimal("100"),
				new BigDecimal("20"), List.of()), NOW);
		org.springframework.test.util.ReflectionTestUtils.setField(plan, "id", 1L);
		return plan;
	}

	private static PlanRequest request() {
		return new PlanRequest("PAPER", "NSE:INFY", Side.LONG, EntryType.MARKET, null, new BigDecimal("98"),
				new BigDecimal("104"), 10);
	}
}
