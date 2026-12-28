package com.algotrade.marketdata.broker;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Reads nobody is waiting for (yesterday's open interest, a year of daily candles, a chain's history). They are
 * marked, so {@link RequestBudget} lets a page someone is looking at go first.
 */
public final class BackgroundWork {

	private static final ScopedValue<Boolean> RUNNING = ScopedValue.newInstance();

	private BackgroundWork() {}

	/** Whether the calling thread does background work. */
	public static boolean running() {
		return RUNNING.isBound();
	}

	/** Runs its tasks one after another, on a virtual thread of this name. */
	public static Executor oneAtATime(String name) {
		ExecutorService one = Executors.newSingleThreadExecutor(Thread.ofVirtual().name(name).factory());
		return task -> one.execute(() -> mark(task));
	}

	static void mark(Runnable task) {
		ScopedValue.where(RUNNING, true).run(task);
	}
}
