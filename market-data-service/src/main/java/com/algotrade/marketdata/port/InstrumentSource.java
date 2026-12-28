package com.algotrade.marketdata.port;

import java.util.List;

import com.algotrade.marketdata.instruments.Instrument;

/** Where a broker's instrument list comes from. */
public interface InstrumentSource {

	/** @param skipped rows that could not be read: left out, never guessed at */
	record Rows(List<Instrument> rows, int skipped) {}

	/**
	 * The whole list, read now.
	 *
	 * @param userId whose login it is read with, when it {@link #needsLogin}
	 * @throws com.algotrade.marketdata.broker.MarketDataException when it cannot be read; the previous list stays
	 */
	Rows load(long userId);

	/** False: the list is public, so it is loaded before anyone asks. */
	boolean needsLogin();
}
