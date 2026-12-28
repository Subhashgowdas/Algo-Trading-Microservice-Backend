package com.algotrade.marketdata.port;

import java.time.Instant;

import com.algotrade.marketdata.reference.ReferenceLists;

/** Where the exchange's public lists come from (NSE's archive); another exchange or vendor is another adapter. */
public interface ReferenceSource {

	/** @throws RuntimeException when the lists cannot be read; the previous ones are kept */
	ReferenceLists load(Instant now);
}
