package com.algotrade.marketdata.candles;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.CandleHistory;
import com.algotrade.marketdata.port.CandleSource;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;

/**
 * Candles of any instrument the broker lists:
 * <ul>
 *   <li><b>Closed days</b> come from the database; a day not there yet is fetched from the broker once
 *       (in as few requests as the broker's per-interval range allows) and kept.</li>
 *   <li><b>Today</b> comes from the broker (reused for {@code today-for}) with the live candles folded in,
 *       so the last candle moves with the ticks. A finished candle is the broker's own; ours only stands in
 *       where the broker has none yet. Reading today also streams the instrument for a while, so the next read
 *       has live candles.</li>
 * </ul>
 * Every candle the broker gives goes through {@link CandleCheck} first. Futures can be read as the broker's
 * continuous series. Open interest comes with every derivative.
 */
public class HistoricalService implements CandleHistory {

	/** Today's candles as the broker gave them. */
	private record Today(Instant fetchedAt, List<Candle> candles) {}

	private final Broker broker;
	private final CandleSource source;
	private final InstrumentCatalog index;
	private final CandleStore store;
	private final CandleCheck check;
	private final LiveCandles live;
	private final TickBook book;
	private final Subscriptions subscriptions;
	private final MarketDataProperties.History settings;
	private final Clock clock;
	private final Map<String, Today> today = new ConcurrentHashMap<>();

	public HistoricalService(Broker broker, CandleSource source, InstrumentCatalog index, CandleStore store,
			CandleCheck check, LiveCandles live, TickBook book, Subscriptions subscriptions,
			MarketDataProperties.History settings, Clock clock) {
		this.broker = broker;
		this.source = source;
		this.index = index;
		this.store = store;
		this.check = check;
		this.live = live;
		this.book = book;
		this.subscriptions = subscriptions;
		this.settings = settings;
		this.clock = clock;
	}

	@Override
	public Candles candles(long userId, String name, Interval interval, LocalDateTime from, LocalDateTime to,
			boolean continuous) {
		Instrument listed = index.require(userId, name);
		// a commodity's candles are its contract's, kept under the contract's name: another one stands for it next month
		Instrument instrument = listed.isCommodity() ? index.require(userId, listed.contract()) : listed;
		if (continuous && !instrument.isFuture()) {
			throw MarketDataException.invalid("continuous is for futures only; " + instrument.instrument() + " is not one.");
		}
		ZoneId zone = clock.getZone();
		Instant now = clock.instant();
		if (from == null) {
			throw MarketDataException.invalid("from is required.");
		}
		Instant start = from.atZone(zone).toInstant();
		Instant end = to == null ? now : min(to.atZone(zone).toInstant(), now);
		if (!start.isBefore(end)) {
			throw MarketDataException.invalid("from must be before to, and before now.");
		}
		LocalDate firstDay = LocalDate.ofInstant(start, zone);
		LocalDate lastDay = LocalDate.ofInstant(end.minusNanos(1), zone);
		int perRequest = source.maxDays(interval);
		long days = ChronoUnit.DAYS.between(firstDay, lastDay) + 1;
		long requests = (days + perRequest - 1) / perRequest;
		if (requests > settings.maxRequests()) {
			throw MarketDataException.invalid("At most " + (long) settings.maxRequests() * perRequest
					+ " days of " + interval.wire() + " candles in one read.");
		}

		LocalDate todayDate = LocalDate.ofInstant(now, zone);
		Instant todayStart = todayDate.atStartOfDay(zone).toInstant();
		List<Candle> out = new ArrayList<>();
		if (firstDay.isBefore(todayDate)) {
			LocalDate pastEnd = lastDay.isBefore(todayDate) ? lastDay : todayDate.minusDays(1);
			fillPast(userId, instrument, interval, continuous, max(firstDay, source.earliest(userId, interval, todayDate)), pastEnd);
			out.addAll(store.read(broker.code(), instrument.instrument(), interval, continuous, start, min(end, todayStart)));
		}
		boolean merged = false;
		if (!lastDay.isBefore(todayDate)) {
			subscriptions.touch(userId, Map.of(instrument.token(), Mode.QUOTE));
			Today fetched = today(userId, instrument, interval, continuous, todayStart, now);
			TreeMap<Long, Candle> todays = new TreeMap<>();
			fetched.candles().forEach(c -> todays.put(c.time(), c));
			merged = foldLive(instrument, interval, continuous, todayStart, todays, fetched.fetchedAt());
			long from2 = Math.max(start.getEpochSecond(), todayStart.getEpochSecond());
			for (Candle c : todays.values()) {
				if (c.time() >= from2 && c.time() < end.getEpochSecond()) {
					out.add(c);
				}
			}
		}
		return new Candles(broker.code(), listed.instrument(), interval.wire(), continuous, out, merged);
	}

	// ---------------------------------------------------------------- closed days

	private void fillPast(long userId, Instrument instrument, Interval interval, boolean continuous, LocalDate first,
			LocalDate last) {
		if (first.isAfter(last)) {
			return;
		}
		Set<LocalDate> cached = store.cachedDays(broker.code(), instrument.instrument(), interval, continuous, first, last);
		LocalDate runStart = null;
		for (LocalDate d = first; !d.isAfter(last); d = d.plusDays(1)) {
			boolean missing = !cached.contains(d);
			if (missing && runStart == null) {
				runStart = d;
			}
			if ((!missing || d.equals(last)) && runStart != null) {
				fetchRun(userId, instrument, interval, continuous, runStart, missing ? d : d.minusDays(1));
				runStart = null;
			}
		}
	}

	private void fetchRun(long userId, Instrument instrument, Interval interval, boolean continuous, LocalDate first,
			LocalDate last) {
		int perRequest = source.maxDays(interval);
		for (LocalDate chunkStart = first; !chunkStart.isAfter(last); chunkStart = chunkStart.plusDays(perRequest)) {
			LocalDate chunkEnd = min(chunkStart.plusDays(perRequest - 1L), last);
			List<Candle> candles = fetch(userId, instrument, interval, continuous, chunkStart.atStartOfDay(),
					chunkEnd.atTime(23, 59, 59));
			store.save(broker.code(), instrument.instrument(), instrument.token(), interval, continuous, candles,
					chunkStart, chunkEnd, clock.instant());
		}
	}

	// ---------------------------------------------------------------- today

	private Today today(long userId, Instrument instrument, Interval interval, boolean continuous,
			Instant todayStart, Instant now) {
		String key = instrument.instrument() + "|" + interval.wire() + "|" + continuous;
		Today kept = today.get(key);
		if (kept != null && !kept.fetchedAt().isBefore(todayStart) && now.isBefore(kept.fetchedAt().plus(settings.todayFor()))) {
			return kept;
		}
		LocalDateTime from = LocalDateTime.ofInstant(todayStart, clock.getZone());
		LocalDateTime to = LocalDateTime.ofInstant(now, clock.getZone()).truncatedTo(ChronoUnit.SECONDS);
		Today fresh = new Today(now, fetch(userId, instrument, interval, continuous, from, to));
		today.put(key, fresh);
		return fresh;
	}

	/** Folds live ticks into today's candles, as the broker gave them at {@code fetchedAt}. @return whether there were any */
	private boolean foldLive(Instrument instrument, Interval interval, boolean continuous, Instant todayStart,
			TreeMap<Long, Candle> todays, Instant fetchedAt) {
		if (continuous) {
			return false; // the continuous series is the broker's own roll; live ticks are one contract's
		}
		if (interval.isDay()) {
			Optional<Tick> tick = book.get(instrument.token()).map(TickBook.Entry::tick)
					.filter(t -> !t.receivedAt().isBefore(todayStart) && !t.at().isBefore(todayStart));
			if (tick.isEmpty() || tick.get().open() == null || tick.get().high() == null || tick.get().low() == null
					|| tick.get().lastPrice() == null || tick.get().open().signum() <= 0) {
				return false;
			}
			Tick t = tick.get();
			long day = todayStart.getEpochSecond();
			Candle fromTick = new Candle(day, t.open(), t.high(), t.low(), t.lastPrice(),
					t.volume() == null ? 0 : t.volume(), t.oi());
			todays.merge(day, fromTick, (brokers, ticks) -> new Candle(day, ticks.open(), ticks.high(), ticks.low(),
					ticks.close(), Math.max(brokers.volume(), ticks.volume()), ticks.oi() != null ? ticks.oi() : brokers.oi()));
			return true;
		}
		List<Candle> liveCandles = live.candles(instrument.token(), instrument.exchange(), interval);
		long finished = fetchedAt.minus(settings.finalAfter()).getEpochSecond()
				- Duration.ofMinutes(interval.minutes()).toSeconds();
		for (Candle c : liveCandles) {
			todays.merge(c.time(), c, (brokers, ours) -> ours.time() <= finished ? brokers : brokers.merge(ours));
		}
		return !liveCandles.isEmpty();
	}

	// ---------------------------------------------------------------- the broker

	private List<Candle> fetch(long userId, Instrument instrument, Interval interval, boolean continuous,
			LocalDateTime from, LocalDateTime to) {
		return check.check(instrument.exchange(), interval,
				source.candles(userId, instrument, interval, continuous, from, to), instrument.instrument());
	}

	private static Instant min(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}

	private static LocalDate min(LocalDate a, LocalDate b) {
		return a.isBefore(b) ? a : b;
	}

	private static LocalDate max(LocalDate a, LocalDate b) {
		return a.isAfter(b) ? a : b;
	}
}
