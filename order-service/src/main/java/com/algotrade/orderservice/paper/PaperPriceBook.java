package com.algotrade.orderservice.paper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.discipline.Quote;

/**
 * The latest price of each instrument for each paper trader: a live one read by
 * {@link PaperPrices} with the trader's own broker login, or one the trader typed (only a fallback,
 * and marked so). Per user: one trader's prices, live or typed, never move another trader's paper.
 * In memory, so one order-service instance and empty after a restart.
 */
@Component
public class PaperPriceBook {

	/** What {@link PaperPrice#source()} says for a typed price. */
	public static final String TYPED = "TYPED";

	/**
	 * One price.
	 *
	 * @param source        the broker whose feed gave it (e.g. ZERODHA), or {@link #TYPED}
	 * @param previousClose the day before's close, when the feed gives it
	 */
	public record PaperPrice(String instrument, BigDecimal lastPrice, BigDecimal previousClose, String source,
			Instant at) {

		public boolean typed() {
			return TYPED.equals(source);
		}

		public Quote quote() {
			return new Quote(instrument, lastPrice, at);
		}
	}

	private record Key(long userId, String instrument) {}

	private final Map<Key, PaperPrice> prices = new ConcurrentHashMap<>();
	private final Clock clock;

	public PaperPriceBook(Clock clock) {
		this.clock = clock;
	}

	/** A price the trader typed. */
	public PaperPrice typed(long userId, String instrument, BigDecimal price) {
		PaperPrice typed = new PaperPrice(instrument, price, null, TYPED, clock.instant());
		prices.put(new Key(userId, instrument), typed);
		return typed;
	}

	/** A price read from {@code source}'s live feed with the trader's login. */
	public PaperPrice live(long userId, String instrument, BigDecimal last, BigDecimal previousClose, String source,
			Instant at) {
		PaperPrice live = new PaperPrice(instrument, last, previousClose, source, at);
		prices.put(new Key(userId, instrument), live);
		return live;
	}

	public Optional<PaperPrice> price(long userId, String instrument) {
		return Optional.ofNullable(prices.get(new Key(userId, instrument)));
	}

	public Optional<Quote> quote(long userId, String instrument) {
		return price(userId, instrument).map(PaperPrice::quote);
	}

	/** The trader's prices, by instrument. */
	public List<PaperPrice> all(long userId) {
		return prices.entrySet().stream().filter(e -> e.getKey().userId() == userId).map(Map.Entry::getValue)
				.sorted(Comparator.comparing(PaperPrice::instrument)).toList();
	}
}
