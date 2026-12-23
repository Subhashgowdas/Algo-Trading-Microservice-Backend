package com.algotrade.orderservice.paper;

import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.Brokers;
import com.algotrade.orderservice.broker.DayQuote;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;

/**
 * Live prices for paper trading. Paper trades on the market's real prices, read from one broker's
 * feed ({@code app.paper.price-feed}, e.g. ZERODHA) with each trader's <em>own</em> login to it,
 * through the broker-neutral {@link BrokerData}: paper never reaches into a broker's code, and one
 * trader's login never prices another trader's paper.
 * <ul>
 *   <li>Logged in: the feed's price, kept in {@link PaperPriceBook} and marked with the feed's code.</li>
 *   <li>Not logged in: {@link Read#loginNeeded()}, and a typed price ({@code PUT /api/paper/prices})
 *       stands in, marked TYPED.</li>
 *   <li>A typed price is refused while the feed is giving one ({@link #LIVE_FOR}): paper results
 *       stay honest.</li>
 * </ul>
 */
@Component
public class PaperPrices {

	/** A live price this recent shuts out typed ones for the instrument. */
	public static final Duration LIVE_FOR = Duration.ofSeconds(30);

	/**
	 * What one read gave.
	 *
	 * @param prices      what the trader's book has for each instrument asked (live or typed); missing:
	 *                    no price at all
	 * @param live        the instruments the feed priced in this read
	 * @param note        why the feed gave nothing, or null
	 * @param loginNeeded the trader is not logged in to the feed's broker today
	 */
	public record Read(Map<String, PaperPrice> prices, Set<String> live, String note, boolean loginNeeded) {}

	private final PaperPriceBook book;
	private final Clock clock;
	private final String feedCode;
	private final Optional<BrokerData> feed;

	public PaperPrices(List<BrokerData> brokerData, PaperPriceBook book, PaperProperties properties, Clock clock) {
		this.book = book;
		this.clock = clock;
		String asked = properties.priceFeed();
		this.feedCode = asked == null || asked.isBlank() ? null : asked.trim().toUpperCase(Locale.ROOT);
		this.feed = brokerData.stream().filter(d -> d.code().equals(feedCode)).findFirst();
	}

	/** A live feed is set and switched on here. */
	public boolean hasFeed() {
		return feed.isPresent();
	}

	/** The broker whose prices (and instrument list) paper uses; null: none is set. */
	public String feedCode() {
		return feedCode;
	}

	public PaperPriceBook book() {
		return book;
	}

	/** Reads the instruments' live prices with the trader's login into the book, and gives the book's prices. */
	public Read read(long userId, Collection<String> instruments) {
		Set<String> names = new LinkedHashSet<>(instruments);
		Set<String> live = new LinkedHashSet<>();
		String note = null;
		boolean loginNeeded = false;
		if (names.isEmpty()) {
			return new Read(Map.of(), Set.of(), null, false);
		}
		if (feed.isEmpty()) {
			note = feedCode == null
					? "Paper has no live price feed set (app.paper.price-feed): only typed prices."
					: "Paper takes live prices from " + Brokers.name(feedCode) + ", which is switched off here: only typed prices.";
		} else {
			try {
				Map<String, DayQuote> read = feed.get().dayQuotes(userId, names);
				for (DayQuote q : read.values()) {
					book.live(userId, q.instrument(), q.lastPrice(), q.previousClose(), feedCode, q.at());
					live.add(q.instrument());
				}
			} catch (BrokerDataException e) {
				loginNeeded = e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN;
				note = loginNeeded
						? "Paper uses live prices from " + Brokers.name(feedCode) + ": log in to " + Brokers.name(feedCode)
								+ " to get them. Until then only typed prices count."
						: e.getMessage();
			}
		}
		Map<String, PaperPrice> prices = new LinkedHashMap<>();
		for (String name : names) {
			book.price(userId, name).ifPresent(p -> prices.put(name, p));
		}
		return new Read(prices, Set.copyOf(live), note, loginNeeded);
	}

	/** The instrument's price for the trader now: live when the feed answers, else the book's (maybe typed). */
	public Optional<Quote> quote(long userId, String instrument) {
		return Optional.ofNullable(read(userId, List.of(instrument)).prices().get(instrument)).map(PaperPrice::quote);
	}

	/** The live price that shuts out a typed one for {@code instrument} now, if any. */
	public Optional<PaperPrice> liveNow(long userId, String instrument) {
		return book.price(userId, instrument)
				.filter(p -> !p.typed() && p.at().isAfter(clock.instant().minus(LIVE_FOR)));
	}
}
