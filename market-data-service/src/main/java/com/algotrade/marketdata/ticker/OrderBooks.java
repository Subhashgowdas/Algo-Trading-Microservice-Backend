package com.algotrade.marketdata.ticker;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.DeepDepth;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;
import com.algotrade.marketdata.ticks.TickBook;

/**
 * The deeper order books of the instruments whose depth is open on a screen, for a broker that has them
 * ({@link DeepDepth}). They come beside the price: while one is not there (the plan has none, the socket is
 * down), a tick keeps the five levels it came with.
 */
public class OrderBooks {

	private static final Logger log = LoggerFactory.getLogger(OrderBooks.class);
	/** A book whose best price is further than this from the last price is not of this instrument: left out. */
	private static final BigDecimal FURTHEST = new BigDecimal("0.25");

	private final DeepDepth source;
	private final Subscriptions subscriptions;
	private final TickBook book = new TickBook();
	private final Ticker ticker;

	private OrderBooks(DeepDepth source, Subscriptions subscriptions, BrokerAccess access, InstrumentCatalog catalog,
			Clock clock, Ticker.Connector connector) {
		this.source = source;
		this.subscriptions = subscriptions;
		this.ticker = source == null ? null : new Ticker(access, source.protocol().apply(catalog), subscriptions, book, List.of(),
				clock, connector);
	}

	/** @param source null: the broker has no deeper books */
	public static OrderBooks of(DeepDepth source, BrokerAccess access, InstrumentCatalog catalog, Clock clock,
			Ticker.Connector connector) {
		// nothing lingers: the few places on the socket are for what is on the screen now
		return new OrderBooks(source, new Subscriptions(Duration.ZERO, clock), access, catalog, clock, connector);
	}

	/** A broker without deeper books. */
	public static OrderBooks none(Clock clock) {
		return of(null, null, null, clock, null);
	}

	/** A screen opens the depth of {@code instruments}. @return what {@link #close} takes; null when there is none to read */
	public String open(long userId, Collection<Instrument> instruments) {
		Map<Long, Mode> tokens = new LinkedHashMap<>();
		if (source != null) {
			instruments.stream().filter(source.gives()).forEach(i -> tokens.put(i.token(), Mode.FULL));
		}
		return tokens.isEmpty() ? null : subscriptions.open(userId, tokens);
	}

	public void close(String id) {
		if (id != null) {
			subscriptions.close(id);
		}
	}

	/** Grows with every change of the book of {@code token}; 0 when there never was one. */
	public long seq(long token) {
		return book.get(token).map(TickBook.Entry::seq).orElse(0L);
	}

	/** {@code tick} with the deeper book, when it is live; else as it is. */
	public Tick deepen(Tick tick) {
		if (source == null || !ticker.isLive(tick.token(), Mode.FULL)) {
			return tick;
		}
		Tick deep = book.get(tick.token()).map(TickBook.Entry::tick).orElse(null);
		if (deep == null || !deepEnough(deep, tick) || !near(deep, tick.lastPrice())) {
			return tick;
		}
		return tick.withDepth(top(deep.bids()), top(deep.asks()));
	}

	/** Run every second, as the price sockets are. */
	public void tick() {
		if (ticker != null) {
			try {
				ticker.tick();
			} catch (RuntimeException e) {
				log.warn("Deeper order books could not be brought in line: {}", e.toString());
			}
		}
	}

	public void stop() {
		if (ticker != null) {
			ticker.stop();
		}
	}

	private List<Depth> top(List<Depth> levels) {
		return levels.size() <= source.levels() ? levels : List.copyOf(levels.subList(0, source.levels()));
	}

	/** A side the deeper book has nothing on, while the price socket has, is a book still being filled. */
	private static boolean deepEnough(Tick deep, Tick tick) {
		return size(deep.bids()) >= size(tick.bids()) && size(deep.asks()) >= size(tick.asks());
	}

	private static int size(List<Depth> levels) {
		return levels == null ? 0 : levels.size();
	}

	private static boolean near(Tick deep, BigDecimal last) {
		Depth best = deep.bestBid() != null ? deep.bestBid() : deep.bestAsk();
		return best != null && (last == null || last.signum() <= 0
				|| best.price().subtract(last).abs().compareTo(last.multiply(FURTHEST)) <= 0);
	}
}
