package com.algotrade.marketdata.fyers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Which Fyers plan each user's app is on, Standard or Prime: how many requests it may make, how many instruments it
 * may stream and how far back its candles go. The profile says it; until it is read, the smaller plan is taken.
 */
class FyersPlans {

	private static final Logger log = LoggerFactory.getLogger(FyersPlans.class);
	private static final Duration ASK_AGAIN = Duration.ofMinutes(5);

	private record Known(Fyers.Plan plan, Instant until) {}

	private final Fyers settings;
	private final Function<BrokerSession, Boolean> isPrime;
	private final Clock clock;
	private final Map<String, Known> known = new ConcurrentHashMap<>();

	/** @param isPrime asks Fyers; throws {@link MarketDataException} when it does not say */
	FyersPlans(Fyers settings, Function<BrokerSession, Boolean> isPrime, Clock clock) {
		this.settings = settings;
		this.isPrime = isPrime;
		this.clock = clock;
	}

	Fyers.Plan of(BrokerSession session) {
		return switch (settings.plan()) {
			case STANDARD -> settings.standard();
			case PRIME -> settings.prime();
			case AUTO -> known.compute(session.apiKey(), (app, k) -> k != null && clock.instant().isBefore(k.until()) ? k
					: ask(session)).plan();
		};
	}

	private Known ask(BrokerSession session) {
		Instant now = clock.instant();
		try {
			boolean prime = isPrime.apply(session);
			log.info("Fyers plan: {}", prime ? "Prime" : "Standard");
			return new Known(prime ? settings.prime() : settings.standard(), now.plus(settings.planFor()));
		} catch (MarketDataException e) {
			log.warn("Fyers plan not known ({}); the Standard plan's limits are kept", e.getMessage());
			return new Known(settings.standard(), now.plus(ASK_AGAIN));
		}
	}
}
