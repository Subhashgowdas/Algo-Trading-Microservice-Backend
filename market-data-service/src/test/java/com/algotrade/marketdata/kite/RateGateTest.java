package com.algotrade.marketdata.kite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** Kite's per-key limits: callers wait their turn, or are refused when the wait is too long. */
class RateGateTest {

	final AtomicLong now = new AtomicLong();
	final List<Long> slept = new ArrayList<>();
	final RateGate gate = new RateGate(3, Duration.ofSeconds(1), now::get, nanos -> slept.add(nanos));

	@Test
	void callsAreSpacedAThirdOfASecondApartPerKey() {
		gate.acquire("a");
		gate.acquire("a");
		gate.acquire("a");
		gate.acquire("b");
		assertThat(slept).containsExactly(333_333_333L, 666_666_666L);
	}

	@Test
	void aCallerThatWouldWaitTooLongIsRefused() {
		for (int i = 0; i < 4; i++) {
			gate.acquire("a");
		}
		assertThatThrownBy(() -> gate.acquire("a")).isInstanceOf(MarketDataException.class)
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(MarketDataException.Reason.RATE_LIMITED);
		now.set(2_000_000_000L);
		gate.acquire("a"); // time passed: free again
	}
}
