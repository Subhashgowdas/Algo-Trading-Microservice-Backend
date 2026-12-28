package com.algotrade.orderservice.paper;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.SettlementPrice;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.discipline.Quote;
import com.algotrade.orderservice.paper.PaperPriceBook.PaperPrice;

/**
 * Live prices for paper trading. Paper trades on the market's real prices, read from the
 * brokers set for it ({@link PaperFeeds}, e.g. ZERODHA, then FYERS) with each trader's <em>own</em>
 * login, through the broker's {@link BrokerPrices}: paper never reaches into a broker's code, and one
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
	 * @param loginNeeded the trader is logged in to none of the feed brokers today
	 */
	public record Read(Map<String, PaperPrice> prices, Set<String> live, String note, boolean loginNeeded) {}

	private final PaperPriceBook book;
	private final Clock clock;
	private final PaperFeeds<BrokerPrices> feeds;

	/** The feed broker is looked up when prices are first read: it is a broker like paper itself. */
	@Autowired
	public PaperPrices(ObjectProvider<Broker> brokers, PaperPriceBook book, PaperProperties properties, Clock clock) {
		this(code -> brokers.orderedStream().filter(b -> b.code().equals(code)).map(Broker::prices).findFirst(), book,
				properties, clock);
	}

	/** @param feeds the prices of a live broker by its code; empty when it is not switched on here */
	public PaperPrices(Function<String, Optional<BrokerPrices>> feeds, PaperPriceBook book, PaperProperties properties,
			Clock clock) {
		this.book = book;
		this.clock = clock;
		this.feeds = new PaperFeeds<>(properties, feeds);
	}

	/** A live feed is set and switched on here. */
	public boolean hasFeed() {
		return feeds.any();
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
		try {
			Optional<PaperFeeds.Answer<Map<String, DayQuote>>> answer = feeds.ask(feed -> feed.dayQuotes(userId, names));
			if (answer.isEmpty()) {
				note = noFeed(": only typed prices.");
			} else {
				for (DayQuote q : answer.get().value().values()) {
					book.live(userId, q.instrument(), q.lastPrice(), q.previousClose(), answer.get().brokerCode(), q.at());
					live.add(q.instrument());
				}
			}
		} catch (BrokerDataException e) {
			loginNeeded = e.reason() == BrokerDataException.Reason.NOT_LOGGED_IN;
			note = loginNeeded
					? "Paper uses live prices from " + feeds.names() + ": log in to " + feeds.names()
							+ " to get them. Until then only typed prices count."
					: e.getMessage();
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

	/**
	 * What an expired contract settles at: the feed broker's verified close of its settlement spot, read
	 * with the trader's own login to it, as a live position would settle.
	 *
	 * @throws BrokerDataException UNAVAILABLE without a feed (then it is settled by hand), or what the feed throws
	 */
	public Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
		return feeds.ask(feed -> feed.settlementPrice(userId, spot, day))
				.orElseThrow(() -> new BrokerDataException(BrokerDataException.Reason.UNAVAILABLE,
						noFeed(": settle the expired contract by hand.")))
				.value();
	}

	private String noFeed(String then) {
		return feeds.names().isEmpty() ? "Paper has no live price feed set (app.paper.price-feed)" + then
				: "Paper takes live prices from " + feeds.names() + ", switched off here" + then;
	}

	/** The live price that shuts out a typed one for {@code instrument} now, if any. */
	public Optional<PaperPrice> liveNow(long userId, String instrument) {
		return book.price(userId, instrument)
				.filter(p -> !p.typed() && p.at().isAfter(clock.instant().minus(LIVE_FOR)));
	}
}
