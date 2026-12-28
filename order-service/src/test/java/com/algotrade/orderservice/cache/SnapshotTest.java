package com.algotrade.orderservice.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.algotrade.orderservice.support.MutableClock;

/** One read for everyone until it changes or grows old; a change inside a transaction counts again at its commit. */
class SnapshotTest {

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-25T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	private final AtomicInteger loads = new AtomicInteger();
	private final Snapshot<Integer> snapshot = new Snapshot<>(loads::incrementAndGet, Duration.ofMinutes(5), clock);

	@AfterEach
	void tearDown() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	void readsOnceUntilItGrowsOld() {
		assertThat(snapshot.get()).isEqualTo(1);
		assertThat(snapshot.get()).isEqualTo(1);
		clock.advance(Duration.ofMinutes(4));
		assertThat(snapshot.get()).isEqualTo(1);
		clock.advance(Duration.ofMinutes(1));
		assertThat(snapshot.get()).isEqualTo(2);
	}

	@Test
	void aChangeIsReadAtOnce() {
		snapshot.get();
		snapshot.changed();
		assertThat(snapshot.get()).isEqualTo(2);
		assertThat(snapshot.get()).isEqualTo(2);
	}

	@Test
	void aChangeInATransactionIsReadAgainAfterItsCommit() {
		snapshot.get();
		TransactionSynchronizationManager.initSynchronization();
		snapshot.changed();
		assertThat(snapshot.get()).isEqualTo(2); // may have read the row before it was committed

		for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations()) {
			s.afterCommit();
		}
		assertThat(snapshot.get()).isEqualTo(3);
	}

	@Test
	void aFailedReadKeepsNothing() {
		AtomicInteger calls = new AtomicInteger();
		Snapshot<String> failing = new Snapshot<>(() -> {
			if (calls.incrementAndGet() == 1) {
				throw new IllegalStateException("database down");
			}
			return "rows";
		}, Duration.ofMinutes(5), clock);

		assertThatThrownBy(failing::get).hasMessage("database down");
		assertThat(failing.get()).isEqualTo("rows");
	}
}
