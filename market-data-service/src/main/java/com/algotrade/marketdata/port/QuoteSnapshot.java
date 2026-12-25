package com.algotrade.marketdata.port;

import java.util.Collection;
import java.util.Map;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** The latest state of instruments for one user: the stream when live, else the broker's quote API. */
public interface QuoteSnapshot {

	/** By instrument token; an instrument with no price is left out. */
	Map<Long, Tick> read(long userId, Collection<Instrument> instruments, Mode mode);
}
