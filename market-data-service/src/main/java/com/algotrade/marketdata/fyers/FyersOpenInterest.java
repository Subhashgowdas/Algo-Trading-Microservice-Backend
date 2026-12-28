package com.algotrade.marketdata.fyers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.options.OptionChainService.Window;
import com.algotrade.marketdata.port.OpenInterest;

/**
 * Open interest at Fyers: the last close's is in the symbol lists; now's comes with live prices, and when they come
 * without it, from the option chain ({@code GET /data/options-chain-v3}), one request for a whole chain.
 */
class FyersOpenInterest implements OpenInterest {

	private static final Logger log = LoggerFactory.getLogger(FyersOpenInterest.class);
	/** Fyers gives at most this many strikes on each side of the money. */
	private static final int MAX_STRIKES = 50;
	private static final int MOST_KEPT = 50;

	private static final class Kept {
		volatile Map<Long, Long> oi = Map.of();
		volatile Instant askedAt = Instant.EPOCH;
	}

	private final BrokerAccess access;
	private final FyersHttp http;
	private final FyersInstruments instruments;
	private final Duration readAgain;
	private final Executor worker;
	private final Clock clock;
	private final Map<String, Kept> chains = new ConcurrentHashMap<>();

	FyersOpenInterest(BrokerAccess access, FyersHttp http, FyersInstruments instruments, Duration readAgain, Executor worker,
			Clock clock) {
		this.access = access;
		this.http = http;
		this.instruments = instruments;
		this.readAgain = readAgain;
		this.worker = worker;
		this.clock = clock;
	}

	@Override
	public Map<String, Long> of(long userId, Collection<String> names) {
		return instruments.previousOi(names);
	}

	@Override
	public Map<Long, Long> now(long userId, Window window) {
		if (chains.size() > MOST_KEPT) {
			chains.clear();
		}
		Kept kept = chains.computeIfAbsent(window.exchange() + "|" + window.underlying() + "|" + window.expiry(), k -> new Kept());
		Instant now = clock.instant();
		synchronized (kept) {
			if (now.isBefore(kept.askedAt.plus(readAgain))) {
				return kept.oi;
			}
			kept.askedAt = now;
		}
		worker.execute(() -> read(userId, window, kept));
		return kept.oi;
	}

	private void read(long userId, Window window, Kept kept) {
		Map<String, Object> query = new LinkedHashMap<>();
		query.put("symbol", window.spot().brokerSymbol());
		query.put("strikecount", Math.min(MAX_STRIKES, window.strikes()));
		Long expiry = instruments.expiryOf(window.exchange(), window.underlying(), window.expiry());
		if (expiry != null) {
			query.put("timestamp", expiry);
		}
		try {
			JsonNode chain = access.with(userId, session -> http.data(session, "options-chain-v3", query)).path("data").path("optionsChain");
			Map<Long, Long> oi = new HashMap<>(kept.oi);
			for (JsonNode leg : chain) {
				if (leg.path("oi").isNumber()) {
					oi.put(leg.path("fyToken").asLong(0), leg.path("oi").asLong());
				}
			}
			kept.oi = Map.copyOf(oi);
		} catch (MarketDataException e) {
			log.debug("Open interest of {} {} not read: {}", window.underlying(), window.expiry(), e.getMessage());
		} catch (RuntimeException e) {
			log.warn("Open interest of {} {} not read", window.underlying(), window.expiry(), e);
		}
	}
}
