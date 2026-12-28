package com.algotrade.marketdata.port;

import java.util.List;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.ticks.Tick;

/** A broker's quote API. */
public interface QuoteSource {

	/** The most instruments one request may name. */
	int perRequest();

	/** The state now of at most {@link #perRequest} instruments; one without a price is left out. */
	List<Tick> quotes(long userId, List<Instrument> instruments);
}
