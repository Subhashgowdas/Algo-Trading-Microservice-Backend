package com.algotrade.marketdata.reference;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.port.ReferenceSource;

/**
 * The exchange's public lists in memory. Nobody waits for them: they load in the background when first asked
 * for and again when old, and until then what is known answers (nothing, at first). A failed load keeps the
 * previous lists.
 */
public class ReferenceIndex {

	private static final Logger log = LoggerFactory.getLogger(ReferenceIndex.class);

	private final ReferenceSource source;
	private final MarketDataProperties.Reference settings;
	private final Clock clock;
	private final Executor loader;
	private final AtomicBoolean loading = new AtomicBoolean();
	private volatile ReferenceLists current = ReferenceLists.NONE;
	private volatile Instant nextLoad = Instant.EPOCH;

	public ReferenceIndex(ReferenceSource source, MarketDataProperties.Reference settings, Clock clock, Executor loader) {
		this.source = source;
		this.settings = settings;
		this.clock = clock;
		this.loader = loader;
	}

	public ReferenceLists current() {
		if (settings.enabled() && !clock.instant().isBefore(nextLoad) && loading.compareAndSet(false, true)) {
			loader.execute(this::load);
		}
		return current;
	}

	private void load() {
		Instant now = clock.instant();
		try {
			ReferenceLists loaded = source.load(now);
			current = loaded;
			nextLoad = now.plus(settings.refreshEvery());
			log.info("Exchange lists loaded: {} ETFs, {} companies with a sector, {} ready-made lists", loaded.etfs().size(),
					loaded.sectors().size(), loaded.groups().size());
		} catch (RuntimeException e) {
			nextLoad = now.plus(settings.retryAfter());
			log.warn("Exchange lists not loaded ({}); tried again in {}", e.getMessage(), settings.retryAfter());
		} finally {
			loading.set(false);
		}
	}
}
