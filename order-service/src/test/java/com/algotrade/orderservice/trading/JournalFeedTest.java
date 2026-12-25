package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.discipline.Side;

class JournalFeedTest {

	private static final Instant NOW = Instant.parse("2026-12-24T06:00:00Z");
	private static final Set<JournalEvent> GTT = Set.of(JournalEvent.GTT_TRIGGERED);

	private final OrderEventRepository events = mock(OrderEventRepository.class);
	private final TradePlanRepository plans = mock(TradePlanRepository.class);
	private final JournalFeed feed = new JournalFeed(events, plans, Clock.fixed(NOW, ZoneOffset.UTC));

	@Test
	void aNewReaderStartsWhereTheJournalEndsWithNoHistory() {
		when(events.lastId(NOW.minus(JournalFeed.SETTLED))).thenReturn(41L);

		assertThat(feed.after(null, GTT)).isEqualTo(new JournalFeed.Page(List.of(), 41));
	}

	@Test
	void linesComeWithTheirPlanAndTheReaderSkipsWhatItDidNotAskFor() {
		when(events.lastId(any())).thenReturn(60L);
		OrderEvent triggered = event(45);
		when(events.findByIdGreaterThanAndIdLessThanEqualAndTypeInOrderById(eq(41L), eq(60L), eq(Set.of("GTT_TRIGGERED")),
				any())).thenReturn(List.of(triggered));
		TradePlan plan = plan();
		when(plans.findAllById(any())).thenReturn(List.of(plan));

		JournalFeed.Page page = feed.after(41L, GTT);

		assertThat(page.next()).isEqualTo(60); // the lines of other types up to there are done with
		assertThat(page.lines()).singleElement().satisfies(line -> {
			assertThat(line.instrument()).isEqualTo("NSE:INFY");
			assertThat(line.type()).isEqualTo("GTT_TRIGGERED");
			assertThat(line.quantity()).isEqualTo(10);
		});
	}

	@Test
	void aFullPageContinuesAfterItsLastLine() {
		when(events.lastId(any())).thenReturn(5000L);
		List<OrderEvent> full = LongStream.rangeClosed(1, JournalFeed.PAGE).mapToObj(JournalFeedTest::event).toList();
		when(events.findByIdGreaterThanAndIdLessThanEqualAndTypeInOrderById(anyLong(), anyLong(), any(), any()))
				.thenReturn(full);
		TradePlan plan = plan();
		when(plans.findAllById(any())).thenReturn(List.of(plan));

		assertThat(feed.after(0L, GTT).next()).isEqualTo(JournalFeed.PAGE);
	}

	@Test
	void nothingNewKeepsTheReadersPlace() {
		when(events.lastId(any())).thenReturn(12L); // e.g. only younger lines since

		assertThat(feed.after(41L, GTT)).isEqualTo(new JournalFeed.Page(List.of(), 41));
	}

	private static OrderEvent event(long id) {
		OrderEvent e = new OrderEvent(7, 3, null, "GTT_TRIGGERED", "Stop fired at 95.", NOW.minusSeconds(60));
		ReflectionTestUtils.setField(e, "id", id);
		return e;
	}

	private static TradePlan plan() {
		TradePlan p = BeanUtils.instantiateClass(TradePlan.class);
		ReflectionTestUtils.setField(p, "id", 3L);
		ReflectionTestUtils.setField(p, "brokerCode", "ZERODHA");
		ReflectionTestUtils.setField(p, "instrument", "NSE:INFY");
		ReflectionTestUtils.setField(p, "side", Side.LONG);
		ReflectionTestUtils.setField(p, "quantity", 10);
		return p;
	}
}
