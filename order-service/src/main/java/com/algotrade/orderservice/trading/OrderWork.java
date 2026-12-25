package com.algotrade.orderservice.trading;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.algotrade.orderservice.mode.ModeContext;
import com.algotrade.orderservice.mode.TradingMode;

/**
 * How order work runs: on the caller's thread, one transaction at a time. Work that a change queues
 * (send the stop and target after an entry fills, cancel the other leg after an exit) runs after
 * that change commits, in order, so a paper fill that triggers more fills is processed without deep
 * recursion. Broker calls happen between transactions, never inside one.
 */
final class OrderWork {

	private static final Logger log = LoggerFactory.getLogger(OrderManager.class);

	/** How many broker calls of one {@link #driveTogether} are under way at once: well below the database pool. */
	private static final int TOGETHER = 5;

	private final TransactionTemplate transactions;
	private final ThreadLocal<Deque<Runnable>> queue = new ThreadLocal<>();
	private final ThreadLocal<List<Runnable>> staged = new ThreadLocal<>();
	private volatile boolean ready;

	OrderWork(TransactionTemplate transactions) {
		this.transactions = transactions;
	}

	/** Runs {@code body} in a transaction, then the work it queued, on this thread. */
	<T> T drive(Supplier<T> body) {
		return drive(body, this::drain);
	}

	/**
	 * As {@link #drive}, but the work {@code body} queued runs side by side, and this waits for all of it. For
	 * work on orders that do not depend on each other: many cancels then take the time the broker's rate
	 * allows, not that plus the wait for every answer.
	 */
	<T> T driveTogether(Supplier<T> body) {
		return drive(body, this::together);
	}

	private <T> T drive(Supplier<T> body, Consumer<Deque<Runnable>> then) {
		if (queue.get() != null) {
			throw new IllegalStateException("Order work started inside order work");
		}
		requireNoTransaction();
		Deque<Runnable> work = new ArrayDeque<>();
		queue.set(work);
		try {
			T result = inTransaction(body);
			then.accept(work);
			return result;
		} finally {
			queue.remove();
		}
	}

	private void together(Deque<Runnable> work) {
		if (work.size() < 2) {
			drain(work);
			return;
		}
		TradingMode mode = ModeContext.require();
		try (ExecutorService threads = Executors.newFixedThreadPool(Math.min(TOGETHER, work.size()),
				Thread.ofVirtual().name("orders-", 0).factory())) {
			work.forEach(task -> threads.execute(() -> ModeContext.run(mode, () -> run(task))));
		}
	}

	/** Runs {@code task} now, or after the work already under way on this thread (in order). */
	void run(Runnable task) {
		Deque<Runnable> running = queue.get();
		if (running != null) {
			running.add(task);
			return;
		}
		runQueued(task);
	}

	private void runQueued(Runnable first) {
		requireNoTransaction();
		Deque<Runnable> work = new ArrayDeque<>();
		queue.set(work);
		try {
			work.add(first);
			drain(work);
		} finally {
			queue.remove();
		}
	}

	private void drain(Deque<Runnable> work) {
		Runnable task;
		while ((task = work.poll()) != null) {
			try {
				task.run();
			} catch (RuntimeException e) {
				// The order rows say where things stand; the reconciler settles what is left open.
				log.error("Order task failed; the reconciler will settle what it left", e);
			}
		}
	}

	/** A transaction whose queued follow-up work runs only if it commits. */
	<T> T inTransaction(Supplier<T> body) {
		List<Runnable> mine = new ArrayList<>();
		staged.set(mine);
		try {
			T result = transactions.execute(status -> body.get());
			queue.get().addAll(mine);
			return result;
		} finally {
			staged.remove();
		}
	}

	void later(Runnable task) {
		List<Runnable> into = staged.get();
		if (into == null) {
			throw new IllegalStateException("Follow-up work must be queued inside a transaction");
		}
		into.add(task);
	}

	boolean isReady() {
		return ready;
	}

	/** Recovery after start-up is done: new orders may be placed. */
	void markReady() {
		ready = true;
	}

	void requireReady() {
		if (!ready) {
			throw new TradingException(TradingError.STARTING, "Orders are being checked with the brokers after a restart;"
					+ " try again in a few seconds.");
		}
	}

	/**
	 * Inside a caller's transaction, "stored before sent" would silently break: the order would not
	 * be committed when the broker is called. So that is refused outright.
	 */
	private static void requireNoTransaction() {
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("Order work must not run inside a transaction: orders are committed before"
					+ " they are sent");
		}
	}
}
