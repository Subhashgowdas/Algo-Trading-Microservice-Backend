package com.algotrade.orderservice.mode;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * The side (paper or live) the current request or job runs on. Bound for the length of one call
 * with a {@link ScopedValue}, so it cannot leak to another request on a reused thread.
 * <p>
 * Every database session opened while it is bound reads and writes that side's schema only (see
 * {@link ModeConnectionProvider}); with nothing bound, only the shared tables (settings, instruments,
 * kill switches) can be reached, and a trade table is an error.
 * <p>
 * Mixing is refused: entering the other side while one is bound throws, so one call can never touch
 * both.
 */
public final class ModeContext {

	private static final ScopedValue<TradingMode> MODE = ScopedValue.newInstance();

	private ModeContext() {}

	/** The side bound now, if any. */
	public static Optional<TradingMode> current() {
		return MODE.isBound() ? Optional.of(MODE.get()) : Optional.empty();
	}

	/** The side bound now. @throws IllegalStateException when none is */
	public static TradingMode require() {
		if (!MODE.isBound()) {
			throw new IllegalStateException("No trading mode bound: trade data needs PAPER or LIVE");
		}
		return MODE.get();
	}

	/** Runs {@code action} on {@code mode}. The same mode again is fine; the other one throws. */
	public static <T> T call(TradingMode mode, Supplier<T> action) {
		if (MODE.isBound()) {
			if (MODE.get() != mode) {
				throw new IllegalStateException("Refused to mix trading modes: " + MODE.get() + " call reached " + mode);
			}
			return action.get();
		}
		return ScopedValue.where(MODE, mode).call(action::get);
	}

	public static void run(TradingMode mode, Runnable action) {
		call(mode, () -> {
			action.run();
			return null;
		});
	}

	/** A key that tells paper's id 5 from live's id 5 (ids are counted per schema). */
	public static String key(long id) {
		return require().name() + ":" + id;
	}
}
