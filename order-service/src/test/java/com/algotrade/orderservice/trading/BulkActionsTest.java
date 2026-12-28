package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.TradingDtos.BulkResult;

/** Square off all and cancel all: each plan on its own, one refused does not hold up the rest. */
class BulkActionsTest {

	private static final long USER = 7;

	private final BrokerSides sides = mock(BrokerSides.class);
	private final PlanViews views = mock(PlanViews.class);
	private final PlanService plans = mock(PlanService.class);
	private final TradePlanRepository repository = mock(TradePlanRepository.class);
	private final OrderManager manager = mock(OrderManager.class);
	private final BulkActions bulk = new BulkActions(sides, views, plans, manager, repository);

	@BeforeEach
	void setUp() {
		when(sides.brokerFor(any())).thenReturn("ZERODHA");
		when(views.reading(any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
	}

	private static TradePlan plan(long id, String broker, Side side, boolean exiting) {
		TradePlan plan = mock(TradePlan.class);
		when(plan.getId()).thenReturn(id);
		when(plan.getBrokerCode()).thenReturn(broker);
		when(plan.getInstrument()).thenReturn("NFO:PLAN" + id);
		when(plan.getSide()).thenReturn(side);
		when(plan.isExitRequested()).thenReturn(exiting);
		return plan;
	}

	@Test
	void positionsSoldAreClosedFirstAndARefusalDoesNotStopTheRest() {
		List<TradePlan> open = List.of(plan(1, "ZERODHA", Side.LONG, false), plan(2, "ZERODHA", Side.SHORT, false),
				plan(3, "ZERODHA", Side.LONG, true), plan(4, "OTHER", Side.LONG, false), plan(5, "ZERODHA", Side.SHORT, false));
		when(repository.findByUserIdAndStatus(USER, PlanStatus.OPEN)).thenReturn(open);
		when(plans.exit(USER, 5L)).thenThrow(new TradingException(TradingError.CONTRACT_EXPIRED, "It stopped trading."));
		when(plans.exit(USER, 2L)).thenThrow(new IllegalStateException("connection lost"));

		List<BulkResult> results = bulk.exitAll(USER, null);

		var order = inOrder(plans);
		order.verify(plans).exit(USER, 2L);
		order.verify(plans).exit(USER, 5L);
		order.verify(plans).exit(USER, 1L);
		verify(plans, never()).exit(USER, 3L); // being closed already
		verify(plans, never()).exit(USER, 4L); // another broker's
		assertThat(results).extracting(BulkResult::planId).containsExactly(2L, 5L, 1L);
		assertThat(results).extracting(BulkResult::code).containsExactly("ERROR", "CONTRACT_EXPIRED", null);
		assertThat(results.getLast().accepted()).isTrue();
	}

	@Test
	void aLegClosesItsWholeStrategyNotItselfAlone() {
		TradePlan leg = plan(6, "ZERODHA", Side.SHORT, false);
		when(leg.isLeg()).thenReturn(true);
		when(leg.getStrategyId()).thenReturn(40L);
		when(repository.findByUserIdAndStatus(USER, PlanStatus.OPEN)).thenReturn(List.of(leg));

		assertThat(bulk.exitAll(USER, null)).singleElement().matches(BulkResult::accepted);
		verify(manager).exitStrategy(USER, 40L);
		verify(plans, never()).exit(USER, 6L);
	}

	@Test
	void everyWaitingEntryIsCancelled() {
		List<TradePlan> waiting = List.of(plan(8, "ZERODHA", Side.LONG, false), plan(9, "ZERODHA", Side.SHORT, false));
		when(repository.findByUserIdAndStatus(USER, PlanStatus.PENDING_ENTRY)).thenReturn(waiting);

		assertThat(bulk.cancelAll(USER, "ZERODHA")).allMatch(BulkResult::accepted).hasSize(2);
		verify(plans).cancel(USER, 8L);
		verify(plans).cancel(USER, 9L);
		verify(plans, never()).exit(anyLong(), anyLong());
	}
}
