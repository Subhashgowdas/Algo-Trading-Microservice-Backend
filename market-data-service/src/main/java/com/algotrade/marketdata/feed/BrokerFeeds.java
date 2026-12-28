package com.algotrade.marketdata.feed;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import com.algotrade.marketdata.broker.MarketDataException;

/**
 * The brokers whose data this service has. An account is answered with its own broker's data only, unless that is off
 * and {@code app.prices-from} names another for it. A paper account
 * has no broker: it trades on the prices of the first broker (in {@code app.feed-order}) the user is logged in to.
 */
public class BrokerFeeds {

	/** The account that trades with no broker. */
	public static final String PAPER = "PAPER";

	private final Map<String, BrokerFeed> feeds = new LinkedHashMap<>();
	private final Map<String, String> pricesFrom;

	public BrokerFeeds(List<BrokerFeed> feeds, List<String> order) {
		this(feeds, order, Map.of());
	}

	/**
	 * @param order      the brokers' codes; those not named come after them
	 * @param pricesFrom a broker whose data is off to the one that stands in for it
	 * @throws IllegalArgumentException for an unknown broker
	 */
	public BrokerFeeds(List<BrokerFeed> feeds, List<String> order, Map<String, String> pricesFrom) {
		Map<String, BrokerFeed> all = feeds.stream()
				.collect(Collectors.toMap(f -> f.broker().code(), f -> f, (a, b) -> a, LinkedHashMap::new));
		for (String code : order) {
			BrokerFeed feed = all.remove(code);
			if (feed == null) {
				throw new IllegalArgumentException("app.feed-order names " + code + "; there is no such broker");
			}
			this.feeds.put(code, feed);
		}
		this.feeds.putAll(all);
		this.pricesFrom = pricesFrom.entrySet().stream().filter(e -> !e.getValue().isBlank())
				.collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> e.getValue().trim().toUpperCase(Locale.ROOT)));
		this.pricesFrom.forEach((code, from) -> {
			if (!this.feeds.containsKey(code) || !this.feeds.containsKey(from)) {
				throw new IllegalArgumentException("app.prices-from " + code + ": " + from + " names no such broker");
			}
		});
	}

	public Collection<BrokerFeed> all() {
		return feeds.values();
	}

	/**
	 * The feed that answers a user's account.
	 *
	 * @param broker a broker's code; PAPER or none: see the class
	 * @throws MarketDataException INVALID for a broker this service has no data of
	 */
	public BrokerFeed of(String broker, long userId) {
		BrokerFeed named = named(broker);
		if (named != null) {
			return named;
		}
		List<BrokerFeed> on = feeds.values().stream().filter(f -> f.access().enabled()).toList();
		if (on.size() < 2) {
			return on.isEmpty() ? first() : on.getFirst();
		}
		return on.stream().filter(f -> loggedIn(f, userId)).findFirst().orElse(on.getFirst());
	}

	/** The feed of a request made for no user (an instrument by name). */
	public BrokerFeed of(String broker) {
		BrokerFeed named = named(broker);
		return named != null ? named
				: feeds.values().stream().filter(f -> f.instruments().loaded().isPresent()).findFirst().orElseGet(this::first);
	}

	/** Null for a paper account, or none named. */
	private BrokerFeed named(String broker) {
		String code = broker == null ? "" : broker.trim().toUpperCase(Locale.ROOT);
		if (code.isEmpty() || PAPER.equals(code)) {
			return null;
		}
		BrokerFeed feed = feeds.get(code);
		if (feed == null) {
			throw MarketDataException.invalid("There is market data of " + String.join(", ", feeds.keySet())
					+ " (and PAPER, which trades on them), not of " + code + ".");
		}
		String from = feed.access().enabled() ? null : pricesFrom.get(code);
		return from == null ? feed : feeds.get(from);
	}

	private BrokerFeed first() {
		return feeds.values().iterator().next();
	}

	private static boolean loggedIn(BrokerFeed feed, long userId) {
		try {
			return feed.access().find(userId).isPresent();
		} catch (MarketDataException e) {
			return false; // broker-service cannot say now
		}
	}
}
