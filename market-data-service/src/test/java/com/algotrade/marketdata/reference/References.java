package com.algotrade.marketdata.reference;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import com.algotrade.marketdata.config.MarketDataProperties;

/** The exchange's lists for tests: known, and loaded at once. */
public final class References {

	private References() {}

	public static ReferenceIndex loaded(ReferenceLists lists, Clock clock) {
		ReferenceIndex index = new ReferenceIndex(now -> lists, settings(true), clock, Runnable::run);
		index.current();
		return index;
	}

	static MarketDataProperties.Reference settings(boolean enabled) {
		return new MarketDataProperties.Reference(enabled, "http://localhost:1", "test", Duration.ofHours(24),
				Duration.ofMinutes(30), Duration.ofSeconds(2), "etfs.csv", "sectors.csv", List.of());
	}
}
