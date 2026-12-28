package com.algotrade.marketdata.broker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.RequestBudget.Limits;

/** A broker's limits per app: callers wait their turn, or are refused when the wait is too long. */
class RequestBudgetTest {

	final AtomicLong now = new AtomicLong();
	final List<Long> slept = new ArrayList<>();
	final TestClock clock = new TestClock("2026-12-23T10:00:00");
	/** Pages' waits are only noted; background work's move the time, as they do in life. */
	final RequestBudget budget = new RequestBudget("Fyers", Duration.ofSeconds(1), 0.5, clock, now::get, nanos -> {
		slept.add(nanos);
		if (BackgroundWork.running()) {
			now.addAndGet(nanos);
		}
	});
	static final Limits THREE_A_SECOND = Limits.perSecond(3);

	@Test
	void callsAreSpacedAThirdOfASecondApartPerKey() {
		budget.acquire("a", THREE_A_SECOND);
		budget.acquire("a", THREE_A_SECOND);
		budget.acquire("a", THREE_A_SECOND);
		budget.acquire("b", THREE_A_SECOND);
		assertThat(slept).containsExactly(333_333_333L, 666_666_666L);
	}

	@Test
	void aCallerThatWouldWaitTooLongIsRefused() {
		for (int i = 0; i < 4; i++) {
			budget.acquire("a", THREE_A_SECOND);
		}
		assertThatThrownBy(() -> budget.acquire("a", THREE_A_SECOND)).isInstanceOf(MarketDataException.class)
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(MarketDataException.Reason.RATE_LIMITED);
		now.set(2_000_000_000L);
		budget.acquire("a", THREE_A_SECOND); // time passed: free again
	}

	@Test
	void noMinuteHasMoreThanItsRequestsWhereverItStarts() {
		Limits limits = new Limits(0, 4, 0);
		for (int i = 0; i < 4; i++) {
			now.set(i * 10_000_000_000L);
			budget.acquire("a", limits);
		}
		now.set(59_500_000_000L);
		budget.acquire("a", limits); // waits until the first is a minute old
		assertThat(slept).containsExactly(500_000_000L);
		now.set(60_000_000_000L);
		assertRefused(() -> budget.acquire("a", limits)); // the second is, only in ten seconds
	}

	@Test
	void backgroundWorkUsesItsShareAndNeverTakesAPagesTurn() {
		Limits limits = new Limits(0, 4, 0);
		BackgroundWork.mark(() -> {
			budget.acquire("a", limits);
			budget.acquire("a", limits);
		});
		assertThat(slept).isEmpty();
		budget.acquire("a", limits); // half of the minute is left for pages
		budget.acquire("a", limits);
		assertThat(slept).isEmpty();
		BackgroundWork.mark(() -> budget.acquire("a", limits));
		assertThat(slept).containsExactly(60_000_000_000L);
	}

	@Test
	void aDaysRequestsAreCountedAndStartAgainTheNextDay() {
		Limits limits = new Limits(0, 0, 2);
		budget.acquire("a", limits);
		budget.acquire("a", limits);
		assertRefused(() -> budget.acquire("a", limits));
		clock.set("2026-12-24T09:00:00");
		budget.acquire("a", limits);
	}

	@Test
	void afterARefusalNothingIsSentForAWhile() {
		budget.pause("a", Duration.ofSeconds(60));
		assertRefused(() -> budget.acquire("a", THREE_A_SECOND));
		budget.acquire("b", THREE_A_SECOND); // another app's key goes on
		now.set(60_000_000_000L);
		budget.acquire("a", THREE_A_SECOND);
	}

	private static void assertRefused(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOf(MarketDataException.class)
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(MarketDataException.Reason.RATE_LIMITED);
	}
}
