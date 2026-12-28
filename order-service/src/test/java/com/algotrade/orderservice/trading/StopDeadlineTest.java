package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.trading.ScriptedBroker.Next;

/** The trader's rule on how soon a position's stop must be at the broker: without it in time, the position closes. */
class StopDeadlineTest {

	private final ScriptedBroker broker = new ScriptedBroker();
	private final TradingHarness h = new TradingHarness(broker);

	{
		broker.listener = h.manager;
	}

	private long filled() {
		long id = h.submitWithStopWithin(5, ScriptedBroker.CODE, "100", "98", "104", 10);
		broker.fill(h.order(id, OrderRole.ENTRY).getTag(), "100");
		return id;
	}

	@Test
	void aStopThatIsAtTheBrokerHasNoDeadline() {
		long id = filled();

		assertThat(h.plan(id).getStopDueAt()).isNull();
		h.clock.advance(Duration.ofSeconds(60));
		h.manager.stopOverdue(id);
		assertThat(h.plan(id).isExitRequested()).isFalse();
	}

	@Test
	void aStopNotConfirmedInTimeClosesThePosition() {
		broker.then(Next.ACCEPT, Next.TIMEOUT_LOST); // the entry goes, its stop gets no answer
		long id = filled();
		assertThat(h.plan(id).getStopDueAt()).isEqualTo(h.clock.instant().plusSeconds(5));

		h.manager.stopOverdue(id); // not due yet
		assertThat(h.plan(id).isExitRequested()).isFalse();
		h.clock.advance(Duration.ofSeconds(6));
		h.manager.stopOverdue(id);

		assertThat(h.eventTypes(id)).contains("STOP_LATE");
		assertThat(h.plan(id).isExitRequested()).isTrue();
	}
}
