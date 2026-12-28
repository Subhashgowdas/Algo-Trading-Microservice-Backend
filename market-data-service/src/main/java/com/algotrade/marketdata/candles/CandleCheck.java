package com.algotrade.marketdata.candles;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Puts a broker's candles right before anyone sees or stores them. Brokers do send candles with a price of zero,
 * a high below the open, the same candle twice, trades from after the close, or out of order; on a chart each is a
 * spike or a gap that never happened, and an indicator or an alert would act on it.
 * <ul>
 *   <li>a candle with a missing, zero or negative price is left out (it is shown as missing, never guessed);</li>
 *   <li>the high and the low always span the open and the close;</li>
 *   <li>a candle outside the session is left out, and one that starts late in its interval counts to it;</li>
 *   <li>two candles of one time become one, and all come out in order.</li>
 * </ul>
 */
public final class CandleCheck {

	private static final Logger log = LoggerFactory.getLogger(CandleCheck.class);

	private final Sessions sessions;

	public CandleCheck(Sessions sessions) {
		this.sessions = sessions;
	}

	/** @param what for the log: the instrument the candles are of */
	public List<Candle> check(String exchange, Interval interval, List<Candle> raw, String what) {
		TreeMap<Long, Candle> checked = new TreeMap<>();
		int leftOut = 0;
		int mended = 0;
		for (Candle c : raw) {
			Instant start = priced(c) ? sessions.bucket(exchange, interval, Instant.ofEpochSecond(c.time())) : null;
			if (start == null) {
				leftOut++;
				continue;
			}
			Candle right = spanning(c, start.getEpochSecond());
			if (right.high() != c.high() || right.low() != c.low()) {
				mended++;
			}
			checked.merge(right.time(), right, Candle::merge);
		}
		int twice = raw.size() - leftOut - checked.size();
		if (leftOut + mended + twice > 0) {
			log.info("{} candles of {}: {} of {} left out, {} put right, {} given twice", interval.wire(), what, leftOut,
					raw.size(), mended, twice);
		}
		return new ArrayList<>(checked.values());
	}

	private static boolean priced(Candle c) {
		return positive(c.open()) && positive(c.high()) && positive(c.low()) && positive(c.close());
	}

	private static boolean positive(BigDecimal price) {
		return price != null && price.signum() > 0;
	}

	private static Candle spanning(Candle c, long start) {
		BigDecimal top = c.open().max(c.close());
		BigDecimal bottom = c.open().min(c.close());
		return new Candle(start, c.open(), c.high().compareTo(top) < 0 ? top : c.high(),
				c.low().compareTo(bottom) > 0 ? bottom : c.low(), c.close(), Math.max(0, c.volume()), c.oi());
	}
}
