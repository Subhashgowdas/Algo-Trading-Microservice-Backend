package com.algotrade.marketdata.candles;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.kite.RateGate;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;

import tools.jackson.databind.JsonNode;

/**
 * Candles of any instrument Zerodha lists, for any of Kite's intervals:
 * <ul>
 *   <li><b>Closed days</b> come from the database; a day not there yet is fetched from Kite once
 *       (in as few requests as Kite's per-interval range allows, at its 3-a-second limit) and kept.</li>
 *   <li><b>Today</b> comes from Kite (reused for {@code today-for}) with the live candles folded in,
 *       so the last candle moves with the ticks. Reading today also streams the instrument for a
 *       while, so the next read has live candles.</li>
 * </ul>
 * Futures can be read as Kite's continuous series. Open interest comes with every derivative.
 */
public class HistoricalService {

	private static final DateTimeFormatter KITE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ");
	private static final DateTimeFormatter REQUEST_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	/** A read's answer. @param live whether live ticks are folded into today's candles */
	public record Candles(String broker, String instrument, String interval, boolean continuous, List<Candle> candles,
			boolean live) {}

	private record Today(Instant fetchedAt, List<Candle> candles) {}

	private final KiteAccess kite;
	private final KiteHttp http;
	private final InstrumentIndex index;
	private final CandleStore store;
	private final LiveCandles live;
	private final TickBook book;
	private final Subscriptions subscriptions;
	private final RateGate gate;
	private final MarketDataProperties.History settings;
	private final Clock clock;
	private final Map<String, Today> today = new ConcurrentHashMap<>();

	public HistoricalService(KiteAccess kite, KiteHttp http, InstrumentIndex index, CandleStore store, LiveCandles live,
			TickBook book, Subscriptions subscriptions, RateGate gate, MarketDataProperties.History settings, Clock clock) {
		this.kite = kite;
		this.http = http;
		this.index = index;
		this.store = store;
		this.live = live;
		this.book = book;
		this.subscriptions = subscriptions;
		this.gate = gate;
		this.settings = settings;
		this.clock = clock;
	}

	/**
	 * Candles starting in [from, to) (IST), oldest first; {@code to} null or later than now: up to now.
	 *
	 * @throws MarketDataException INVALID for a bad range, NOT_FOUND for an unknown instrument
	 */
	public Candles candles(long userId, String name, Interval interval, LocalDateTime from, LocalDateTime to,
			boolean continuous) {
		Instrument instrument = index.require(userId, name);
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
		long days = ChronoUnit.DAYS.between(firstDay, lastDay) + 1;
		long requests = (days + interval.maxDaysPerRequest() - 1) / interval.maxDaysPerRequest();
		if (requests > settings.maxRequests()) {
			throw MarketDataException.invalid("At most " + (long) settings.maxRequests() * interval.maxDaysPerRequest()
					+ " days of " + interval.wire() + " candles in one read.");
		}
		LocalDate todayDate = LocalDate.ofInstant(now, zone);
		Instant todayStart = todayDate.atStartOfDay(zone).toInstant();

		List<Candle> out = new ArrayList<>();
		if (firstDay.isBefore(todayDate)) {
			LocalDate pastEnd = lastDay.isBefore(todayDate) ? lastDay : todayDate.minusDays(1);
			fillPast(userId, instrument, interval, continuous, firstDay, pastEnd);
			out.addAll(store.read(KiteAccess.BROKER, instrument.instrument(), interval, continuous, start, min(end, todayStart)));
		}
		boolean merged = false;
		if (!lastDay.isBefore(todayDate)) {
			subscriptions.touch(userId, Map.of(instrument.token(), Mode.QUOTE));
			TreeMap<Long, Candle> todays = new TreeMap<>();
			for (Candle c : today(userId, instrument, interval, continuous, todayStart, now)) {
				todays.put(c.time(), c);
			}
			merged = foldLive(instrument, interval, continuous, todayStart, todays);
			long from2 = Math.max(start.getEpochSecond(), todayStart.getEpochSecond());
			for (Candle c : todays.values()) {
				if (c.time() >= from2 && c.time() < end.getEpochSecond()) {
					out.add(c);
				}
			}
		}
		return new Candles(KiteAccess.BROKER, instrument.instrument(), interval.wire(), continuous, out, merged);
	}

	// ---------------------------------------------------------------- closed days

	private void fillPast(long userId, Instrument instrument, Interval interval, boolean continuous, LocalDate first,
			LocalDate last) {
		Set<LocalDate> cached = store.cachedDays(KiteAccess.BROKER, instrument.instrument(), interval, continuous, first, last);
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
		for (LocalDate chunkStart = first; !chunkStart.isAfter(last);
				chunkStart = chunkStart.plusDays(interval.maxDaysPerRequest())) {
			LocalDate chunkEnd = min(chunkStart.plusDays(interval.maxDaysPerRequest() - 1L), last);
			List<Candle> candles = fetch(userId, instrument, interval, continuous, chunkStart.atStartOfDay(),
					chunkEnd.atTime(23, 59, 59));
			store.save(KiteAccess.BROKER, instrument.instrument(), instrument.token(), interval, continuous, candles,
					chunkStart, chunkEnd, clock.instant());
		}
	}

	// ---------------------------------------------------------------- today

	private List<Candle> today(long userId, Instrument instrument, Interval interval, boolean continuous,
			Instant todayStart, Instant now) {
		String key = instrument.instrument() + "|" + interval.wire() + "|" + continuous;
		Today kept = today.get(key);
		if (kept != null && !kept.fetchedAt().isBefore(todayStart) && now.isBefore(kept.fetchedAt().plus(settings.todayFor()))) {
			return kept.candles();
		}
		LocalDateTime from = LocalDateTime.ofInstant(todayStart, clock.getZone());
		LocalDateTime to = LocalDateTime.ofInstant(now, clock.getZone()).truncatedTo(ChronoUnit.SECONDS);
		List<Candle> candles = fetch(userId, instrument, interval, continuous, from, to);
		today.put(key, new Today(now, candles));
		return candles;
	}

	/** Folds live ticks into today's candles. @return whether there were any */
	private boolean foldLive(Instrument instrument, Interval interval, boolean continuous, Instant todayStart,
			TreeMap<Long, Candle> todays) {
		if (continuous) {
			return false; // the continuous series is Kite's own roll; live ticks are one contract's
		}
		if (interval.isDay()) {
			Optional<Tick> tick = book.get(instrument.token()).map(TickBook.Entry::tick)
					.filter(t -> !t.receivedAt().isBefore(todayStart));
			if (tick.isEmpty() || tick.get().open() == null || tick.get().high() == null || tick.get().low() == null
					|| tick.get().lastPrice() == null || tick.get().open().signum() <= 0) {
				return false;
			}
			Tick t = tick.get();
			long day = todayStart.getEpochSecond();
			Candle fromTick = new Candle(day, t.open(), t.high(), t.low(), t.lastPrice(),
					t.volume() == null ? 0 : t.volume(), t.oi());
			todays.merge(day, fromTick, (kiteDay, ticks) -> new Candle(day, ticks.open(), ticks.high(), ticks.low(),
					ticks.close(), Math.max(kiteDay.volume(), ticks.volume()), ticks.oi() != null ? ticks.oi() : kiteDay.oi()));
			return true;
		}
		List<Candle> liveCandles = live.candles(instrument.token(), instrument.exchange(), interval);
		for (Candle c : liveCandles) {
			todays.merge(c.time(), c, Candle::merge);
		}
		return !liveCandles.isEmpty();
	}

	// ---------------------------------------------------------------- Kite

	private List<Candle> fetch(long userId, Instrument instrument, Interval interval, boolean continuous,
			LocalDateTime from, LocalDateTime to) {
		JsonNode data = kite.with(userId, session -> {
			gate.acquire(session.apiKey());
			return http.historical(session, instrument.token(), interval.wire(), REQUEST_TIME.format(from),
					REQUEST_TIME.format(to), continuous, instrument.hasOpenInterest());
		});
		return parse(data.path("candles"));
	}

	static List<Candle> parse(JsonNode rows) {
		List<Candle> out = new ArrayList<>();
		if (rows == null || !rows.isArray()) {
			return out;
		}
		for (JsonNode row : rows) {
			if (!row.isArray() || row.size() < 6) {
				continue;
			}
			try {
				long time = OffsetDateTime.parse(row.get(0).asString(), KITE_TIME).toEpochSecond();
				Long oi = row.size() > 6 ? Numbers.whole(row.get(6)) : null;
				Long volume = Numbers.whole(row.get(5));
				out.add(new Candle(time, Numbers.decimal(row.get(1)), Numbers.decimal(row.get(2)), Numbers.decimal(row.get(3)),
						Numbers.decimal(row.get(4)), volume == null ? 0 : volume, oi));
			} catch (RuntimeException e) {
				// a row that cannot be read is left out
			}
		}
		out.removeIf(c -> c.open() == null || c.high() == null || c.low() == null || c.close() == null);
		return out;
	}

	private static Instant min(Instant a, Instant b) {
		return a.isBefore(b) ? a : b;
	}

	private static LocalDate min(LocalDate a, LocalDate b) {
		return a.isBefore(b) ? a : b;
	}
}
