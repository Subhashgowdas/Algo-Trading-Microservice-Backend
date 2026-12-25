package com.algotrade.orderservice.broker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** A burst up to the broker's rate goes at once; then each order waits its turn, or is refused past the wait. */
class OrderRateGateTest {

	private static final long MS = 1_000_000L;

	private final AtomicLong now = new AtomicLong(1_000 * MS);
	private final List<Long> slept = new ArrayList<>();
	private final OrderRateGate gate = new OrderRateGate(Duration.ofMillis(500), now::get, nanos -> {
		slept.add(nanos);
		now.addAndGet(nanos);
	});

	@Test
	void aBurstUpToTheRateGoesAtOnce() {
		for (int i = 0; i < 10; i++) {
			assertThat(gate.pass("ZERODHA", 1, 10)).isTrue();
		}
		assertThat(slept).isEmpty();
	}

	@Test
	void pastTheBurstEachWaitsItsTurn() {
		for (int i = 0; i < 10; i++) {
			gate.pass("ZERODHA", 1, 10);
		}
		assertThat(gate.pass("ZERODHA", 1, 10)).isTrue();
		assertThat(slept).containsExactly(100 * MS); // one token every 100 ms at 10 a second
	}

	@Test
	void aWaitLongerThanAllowedIsRefusedAndTakesNothing() {
		OrderRateGate tight = new OrderRateGate(Duration.ofMillis(150), now::get, nanos -> {}); // no time passes
		for (int i = 0; i < 10; i++) {
			tight.pass("ZERODHA", 1, 10);
		}
		assertThat(tight.pass("ZERODHA", 1, 10)).isTrue(); // 100 ms
		assertThat(tight.pass("ZERODHA", 1, 10)).isFalse(); // 200 ms: too long
		now.addAndGet(200 * MS);
		assertThat(tight.pass("ZERODHA", 1, 10)).isTrue(); // the refused one took no token
	}

	@Test
	void eachBrokerAndUserHasItsOwnTurns() {
		for (int i = 0; i < 10; i++) {
			gate.pass("ZERODHA", 1, 10);
		}
		assertThat(gate.pass("ZERODHA", 2, 10)).isTrue();
		assertThat(gate.pass("PAPER", 1, 10)).isTrue();
		assertThat(slept).isEmpty();
	}

	@Test
	void tokensComeBackWithTimeButNoMoreThanTheRate() {
		for (int i = 0; i < 10; i++) {
			gate.pass("ZERODHA", 1, 10);
		}
		now.addAndGet(60_000 * MS); // a quiet minute
		for (int i = 0; i < 10; i++) {
			assertThat(gate.pass("ZERODHA", 1, 10)).isTrue();
		}
		assertThat(slept).isEmpty();
		assertThat(gate.pass("ZERODHA", 1, 10)).isTrue();
		assertThat(slept).hasSize(1);
	}

	@Test
	void anInterruptedWaitSendsNothingAndGivesItsTokenBack() {
		AtomicLong clock = new AtomicLong();
		OrderRateGate interrupted = new OrderRateGate(Duration.ofSeconds(1), clock::get, nanos -> {
			throw new InterruptedException();
		});
		assertThat(interrupted.pass("ZERODHA", 1, 1)).isTrue();
		assertThat(interrupted.pass("ZERODHA", 1, 1)).isFalse();
		assertThat(Thread.interrupted()).isTrue(); // the flag is kept (and cleared here)
		clock.addAndGet(1_000 * MS);
		assertThat(interrupted.pass("ZERODHA", 1, 1)).isTrue(); // a full token again: nothing was taken
	}

	@Test
	void openNeverWaitsAndARateIsAtLeastOne() {
		OrderRateGate open = OrderRateGate.open();
		for (int i = 0; i < 1000; i++) {
			assertThat(open.pass("ZERODHA", 1, 1)).isTrue();
		}
		assertThatThrownBy(() -> gate.pass("ZERODHA", 1, 0)).isInstanceOf(IllegalArgumentException.class);
	}
}
