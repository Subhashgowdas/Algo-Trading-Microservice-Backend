package com.algotrade.marketdata.port;

import java.util.Collection;
import java.util.Map;

import com.algotrade.marketdata.options.OptionChainService;

/** Open interest that live prices do not carry. Neither method waits: what is not known yet is left out. */
public interface OpenInterest {

	/** At the last close, by instrument (EXCHANGE:SYMBOL). */
	Map<String, Long> of(long userId, Collection<String> instruments);

	/** Now, of a chain's contracts whose prices came without it, by instrument token. */
	default Map<Long, Long> now(long userId, OptionChainService.Window window) {
		return Map.of();
	}
}
