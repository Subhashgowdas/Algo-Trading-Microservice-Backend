package com.algotrade.orderservice.paper;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.port.BrokerMarket;
import com.algotrade.orderservice.cache.TtlCache;
import com.algotrade.security.brokersession.BrokerSessionException;

/**
 * Whose market a paper account trades on: the first of its feed brokers ({@code app.paper.price-feed}) the
 * trader is logged in to, the one its prices and margins come from ({@link PaperFeeds}). Without a login, or
 * while logins cannot be read, the one they used last; before any, the first that is switched on here.
 */
@Component
public class PaperMarket implements BrokerMarket {

	/** A login found is trusted this long; a missing one is looked for again each time. */
	static final Duration LOGIN_FOR = Duration.ofMinutes(1);
	private static final int USERS = 1000;

	private final ObjectProvider<Broker> brokers;
	private final PaperProperties properties;
	private final TtlCache<Long, Optional<String>> loggedIn;
	private final Map<Long, String> last = new ConcurrentHashMap<>();

	/** The feed brokers are looked up when first asked: they are brokers like paper itself. */
	public PaperMarket(ObjectProvider<Broker> brokers, PaperProperties properties, Clock clock) {
		this.brokers = brokers;
		this.properties = properties;
		this.loggedIn = new TtlCache<>(LOGIN_FOR, USERS, Optional::isPresent, clock);
	}

	@Override
	public List<String> codes(long userId) {
		List<Broker> on = properties.feedCodes().stream()
				.flatMap(code -> brokers.orderedStream().filter(b -> b.code().equals(code)).limit(1)).toList();
		List<String> codes = on.stream().map(Broker::code).toList();
		if (codes.size() < 2) {
			return codes.isEmpty() ? properties.feedCodes() : codes;
		}
		loggedIn.get(userId, user -> loggedInTo(on, user)).ifPresent(code -> last.put(userId, code));
		String own = last.get(userId);
		return own == null || !codes.contains(own) ? codes
				: Stream.concat(Stream.of(own), codes.stream().filter(code -> !code.equals(own))).toList();
	}

	private static Optional<String> loggedInTo(List<Broker> on, long userId) {
		for (Broker broker : on) {
			try {
				if (broker.loggedIn(userId)) {
					return Optional.of(broker.code());
				}
			} catch (BrokerSessionException e) {
				return Optional.empty(); // not known now: the last one stays
			}
		}
		return Optional.empty();
	}
}
