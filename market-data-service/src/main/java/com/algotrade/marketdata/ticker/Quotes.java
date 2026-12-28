package com.algotrade.marketdata.ticker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.QuoteSource;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;

/**
 * The latest state of instruments for one user: from the stream when it is live for them, else
 * from the broker's quote API, which also fills the book; a price read there {@code reuseFor} ago or less is not
 * asked again. A read subscribes what it read for a while, so the next one comes from the stream.
 */
public class Quotes implements QuoteSnapshot {

	private final BrokerAccess access;
	private final QuoteSource source;
	private final TickBook book;
	private final Ticker ticker;
	private final Subscriptions subscriptions;
	private final Duration reuseFor;
	private final Clock clock;

	public Quotes(BrokerAccess access, QuoteSource source, TickBook book, Ticker ticker, Subscriptions subscriptions,
			Duration reuseFor, Clock clock) {
		this.access = access;
		this.source = source;
		this.book = book;
		this.ticker = ticker;
		this.subscriptions = subscriptions;
		this.reuseFor = reuseFor;
		this.clock = clock;
	}

	/**
	 * Ticks by token; an instrument the broker gives nothing for is left out.
	 *
	 * @throws com.algotrade.marketdata.broker.MarketDataException OFF, NOT_LOGGED_IN, UNAVAILABLE, RATE_LIMITED
	 */
	@Override
	public Map<Long, Tick> read(long userId, Collection<Instrument> instruments, Mode mode, Use use) {
		access.session(userId); // never an answer without the user's own login
		Map<Long, Mode> wanted = new LinkedHashMap<>();
		instruments.forEach(i -> wanted.put(i.token(), mode));
		subscriptions.touch(userId, wanted, use);
		Map<Long, Tick> out = new LinkedHashMap<>();
		Map<Long, Instrument> asked = new LinkedHashMap<>(); // a commodity and its contract share one price
		for (Instrument i : instruments) {
			usable(i.token(), mode).ifPresentOrElse(t -> out.put(i.token(), t), () -> asked.putIfAbsent(i.token(), i));
		}
		List<Instrument> missing = List.copyOf(asked.values());
		for (int from = 0; from < missing.size(); from += source.perRequest()) {
			List<Instrument> chunk = missing.subList(from, Math.min(missing.size(), from + source.perRequest()));
			for (Tick t : source.quotes(userId, chunk)) {
				book.put(t);
				book.get(t.token()).ifPresent(e -> out.put(t.token(), e.tick()));
			}
		}
		return out;
	}

	@Override
	public Instant asOf(Tick tick) {
		return Tick.STREAM.equals(tick.source()) ? ticker.currentAt(tick.token()).orElse(tick.receivedAt()) : tick.receivedAt();
	}

	private Optional<Tick> usable(long token, Mode mode) {
		Optional<Tick> tick = book.get(token).map(TickBook.Entry::tick);
		if (tick.isEmpty()) {
			return tick;
		}
		Instant now = clock.instant();
		boolean justRead = Tick.REST.equals(tick.get().source()) && now.isBefore(tick.get().receivedAt().plus(reuseFor));
		return justRead || tick.get().mode().ordinal() >= mode.ordinal() && ticker.isLive(token, mode) ? tick : Optional.empty();
	}
}
