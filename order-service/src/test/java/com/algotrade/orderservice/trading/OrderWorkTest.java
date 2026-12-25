package com.algotrade.orderservice.trading;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

class OrderWorkTest {

	final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
	final OrderWork work = new OrderWork(new TransactionTemplate(transactions));
	final List<String> done = new CopyOnWriteArrayList<>();

	OrderWorkTest() {
		when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
	}

	@Test
	void workDrivenTogetherRunsSideBySideOnTheSameSideAndIsWaitedFor() {
		CountDownLatch bothStarted = new CountDownLatch(2);

		int result = ModeContext.call(TradingMode.PAPER, () -> work.driveTogether(() -> {
			for (int i = 0; i < 2; i++) {
				work.later(() -> {
					bothStarted.countDown();
					try {
						// One after the other, the first would wait here for ever.
						assertThat(bothStarted.await(5, TimeUnit.SECONDS)).isTrue();
					} catch (InterruptedException e) {
						throw new IllegalStateException(e);
					}
					done.add(ModeContext.require().name());
				});
			}
			return 2;
		}));

		assertThat(result).isEqualTo(2);
		assertThat(done).containsExactly("PAPER", "PAPER");
	}

	@Test
	void oneFailureDoesNotStopTheOthersAndFollowUpWorkRuns() {
		ModeContext.run(TradingMode.LIVE, () -> work.driveTogether(() -> {
			work.later(() -> {
				throw new IllegalStateException("broker trouble");
			});
			work.later(() -> work.inTransaction(() -> {
				work.later(() -> done.add("follow-up"));
				return null;
			}));
			return null;
		}));

		assertThat(done).containsExactly("follow-up");
	}
}
