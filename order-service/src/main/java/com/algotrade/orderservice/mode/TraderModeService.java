package com.algotrade.orderservice.mode;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The paper/live switch of each user: which side their requests work on. Switching changes only
 * what the user sees and does next; trades already running on either side go on untouched.
 * <p>
 * Read on every trading request, so it is kept in memory after the first read (one order-service
 * instance; a second instance would need a shared cache or a read per request).
 */
@Service
public class TraderModeService {

	/** A user who never switched works on paper. */
	public static final TradingMode DEFAULT = TradingMode.PAPER;

	private final TraderModeRepository modes;
	private final Clock clock;
	private final Map<Long, TradingMode> known = new ConcurrentHashMap<>();

	public TraderModeService(TraderModeRepository modes, Clock clock) {
		this.modes = modes;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public TradingMode current(long userId) {
		TradingMode cached = known.get(userId);
		if (cached != null) {
			return cached;
		}
		TradingMode stored = modes.findById(userId).map(TraderMode::getMode).orElse(DEFAULT);
		known.put(userId, stored);
		return stored;
	}

	/**
	 * No transaction of its own: the repository commits the save, and only then is the new mode
	 * remembered, so a failed save never leaves a mode in memory that the database does not have.
	 */
	public TradingMode switchTo(long userId, TradingMode mode) {
		TraderMode row = modes.findById(userId).orElse(null);
		if (row == null) {
			modes.save(new TraderMode(userId, mode, clock.instant()));
		} else if (row.getMode() != mode) {
			row.switchTo(mode, clock.instant());
			modes.save(row);
		}
		known.put(userId, mode);
		return mode;
	}
}
