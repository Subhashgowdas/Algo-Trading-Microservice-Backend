package com.algotrade.orderservice.marketdata;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.cache.TtlCache;
import com.algotrade.orderservice.discipline.Quote;

/**
 * A live broker's prices from market-data-service, the one place order-service reads them: its
 * ticker streams what is asked, so the watchlist and the engine never spend the broker's quote
 * limit. When it cannot answer, nothing is made up: UNAVAILABLE (a missing login stays
 * NOT_LOGGED_IN).
 * <ul>
 *   <li>A price is kept for {@link #QUOTE_FOR}: the order ticket asks as the trader types.</li>
 *   <li>Day quotes are kept for {@link #DAY_QUOTE_FOR}; when the service does not answer, what was
 *       read in the last {@link #DAY_QUOTE_STALE_FOR} is given instead.</li>
 * </ul>
 * Everything kept is kept per user: what one user's login read is never given to another. At most
 * {@link #KEPT} prices are held; past that the cache starts again (see {@link TtlCache#put}).
 */
public final class MarketDataPrices implements BrokerPrices {

	static final Duration QUOTE_FOR = Duration.ofSeconds(1);
	static final Duration DAY_QUOTE_FOR = Duration.ofSeconds(2);
	static final Duration DAY_QUOTE_STALE_FOR = Duration.ofSeconds(30);
	/** market-data-service answers up to this many instruments a call. */
	static final int BATCH = 500;
	static final int KEPT = 50_000;
	private static final String LTP = "ltp";
	private static final String QUOTE = "quote";

	private record Key(long userId, String instrument) {}

	/** A day quote and when it was read (empty: the service had none for it). */
	private record Read(Optional<DayQuote> quote, Instant at) {}

	private final PriceFeed feed;
	private final Clock clock;
	private final TtlCache<Key, Optional<Quote>> quotes;
	/** Kept for {@link #DAY_QUOTE_STALE_FOR}; fresh for {@link #DAY_QUOTE_FOR} of that. */
	private final TtlCache<Key, Read> dayQuotes;

	public MarketDataPrices(PriceFeed feed, Clock clock) {
		this.feed = feed;
		this.clock = clock;
		this.quotes = new TtlCache<>(QUOTE_FOR, KEPT, clock);
		this.dayQuotes = new TtlCache<>(DAY_QUOTE_STALE_FOR, KEPT, clock);
	}

	@Override
	public Optional<Quote> quote(long userId, String instrument) {
		return quotes.get(new Key(userId, instrument), key -> {
			PriceFeed.FeedQuote f = feed.quotes(userId, List.of(instrument), LTP).get(instrument);
			return Optional.ofNullable(f).map(q -> new Quote(instrument, q.lastPrice(), q.at()));
		});
	}

	@Override
	public Map<String, DayQuote> dayQuotes(long userId, Collection<String> instruments) {
		Instant now = clock.instant();
		List<String> missing = instruments.stream().distinct()
				.filter(i -> dayQuotes.peek(new Key(userId, i)).filter(r -> now.isBefore(r.at().plus(DAY_QUOTE_FOR)))
						.isEmpty())
				.toList();
		Map<String, Read> read = new LinkedHashMap<>();
		try {
			for (int from = 0; from < missing.size(); from += BATCH) {
				List<String> batch = missing.subList(from, Math.min(missing.size(), from + BATCH));
				Map<String, PriceFeed.FeedQuote> fed = feed.quotes(userId, batch, QUOTE);
				for (String instrument : batch) {
					PriceFeed.FeedQuote f = fed.get(instrument);
					Read r = new Read(f == null ? Optional.empty()
							: Optional.of(new DayQuote(instrument, f.lastPrice(), f.previousClose(), f.at())), now);
					read.put(instrument, r);
					dayQuotes.put(new Key(userId, instrument), r);
				}
			}
		} catch (BrokerDataException e) {
			if (e.reason() != Reason.UNAVAILABLE || !allRecent(userId, missing, read)) {
				throw e;
			}
		}
		Map<String, DayQuote> result = new LinkedHashMap<>();
		for (String instrument : instruments) {
			Optional.ofNullable(read.get(instrument)).or(() -> dayQuotes.peek(new Key(userId, instrument)))
					.flatMap(Read::quote).ifPresent(q -> result.put(instrument, q));
		}
		return result;
	}

	/** Never kept: asked once a minute at most, per plan, around an expiry. */
	@Override
	public Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
		return feed.settlementPrice(userId, spot, day);
	}

	/** Every one of them read with this user's login now or in the last {@link #DAY_QUOTE_STALE_FOR}. */
	private boolean allRecent(long userId, List<String> instruments, Map<String, Read> read) {
		return instruments.stream().allMatch(i -> read.containsKey(i) || dayQuotes.peek(new Key(userId, i)).isPresent());
	}

	/** The prices of the broker under {@code brokerCode}; every read is UNAVAILABLE while no market-data-service is set. */
	public static BrokerPrices of(String brokerCode, MarketDataServiceProperties properties, Clock clock) {
		return properties.enabled()
				? new MarketDataPrices(new MarketDataServiceFeed(brokerCode, properties, clock), clock)
				: off(BrokerProfile.name(brokerCode)
						+ " prices come from market-data-service, and app.market-data.url is not set.");
	}

	/** Prices that cannot be read here: every read is UNAVAILABLE, with {@code why}. */
	public static BrokerPrices off(String why) {
		return new BrokerPrices() {
			@Override
			public Optional<Quote> quote(long userId, String instrument) {
				throw new BrokerDataException(Reason.UNAVAILABLE, why);
			}

			@Override
			public Map<String, DayQuote> dayQuotes(long userId, Collection<String> instruments) {
				throw new BrokerDataException(Reason.UNAVAILABLE, why);
			}

			@Override
			public Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
				throw new BrokerDataException(Reason.UNAVAILABLE, why);
			}
		};
	}
}
