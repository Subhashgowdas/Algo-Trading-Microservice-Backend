package com.algotrade.marketdata.options;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;

import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.DailyFigures;
import com.algotrade.marketdata.port.CandleHistory;
import com.algotrade.marketdata.port.OpenInterest;

/**
 * Each contract's open interest at the last close, so a chain can show the day's OI change, for a broker
 * whose prices carry only today's OI. The chain shows the change as soon as the next push after it is known.
 */
public class PreviousOi extends DailyFigures<Long> implements OpenInterest {

	/** Holidays and weekends: the last close is within this many days. */
	static final int LOOK_BACK_DAYS = 10;

	/** @param worker runs the reads one after another (a single thread: the historical API allows 3 a second) */
	public PreviousOi(CandleHistory history, Executor worker, Clock clock) {
		super(history, LOOK_BACK_DAYS, PreviousOi::last, worker, clock);
	}

	/** None for a new contract. */
	private static Optional<Long> last(List<Candle> days) {
		return days.stream().map(Candle::oi).filter(Objects::nonNull).reduce((a, b) -> b);
	}
}
