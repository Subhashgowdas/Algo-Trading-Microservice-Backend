package com.algotrade.marketdata.port;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** The latest state of instruments for one user: the stream when live, else the broker's quote API. */
public interface QuoteSnapshot {

	/** What a read is for: it decides who is streamed when a broker's socket does not take everything. */
	enum Use {
		/** Open positions, waiting orders, charts: streamed before anything else. */
		RELIED_ON,
		/** On a page now. */
		SHOWN,
		/** Read a moment ago, and perhaps again. */
		READ,
		/** Read once (a scan of hundreds): not streamed for it. */
		ONCE
	}

	/** By instrument token; an instrument with no price is left out. */
	default Map<Long, Tick> read(long userId, Collection<Instrument> instruments, Mode mode) {
		return read(userId, instruments, mode, Use.READ);
	}

	Map<Long, Tick> read(long userId, Collection<Instrument> instruments, Mode mode, Use use);

	/**
	 * When {@code tick}'s price was last known to be the current one: while its stream is live that is now, however long
	 * ago the last trade was, since a new price would have come; else when it was read.
	 */
	default Instant asOf(Tick tick) {
		return tick.receivedAt();
	}
}
