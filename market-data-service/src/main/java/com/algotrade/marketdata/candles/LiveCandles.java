package com.algotrade.marketdata.candles;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongFunction;

import org.springframework.scheduling.annotation.Scheduled;

import com.algotrade.marketdata.ticks.Tick;

/**
 * Today's one-minute candles of every streamed instrument, built from its ticks: open, high, low
 * and close from the last price, volume from the rise in the day's traded volume, open interest
 * from the last tick. Longer intervals are folded from these minutes. They cover only the time
 * since the instrument was first streamed today, so {@link HistoricalService} folds them into
 * Kite's own candles ({@link Candle#merge}).
 */
public class LiveCandles implements Consumer<Tick> {

	/** One minute in a day has at most this many minutes after it. */
	private static final int MAX_MINUTES = 24 * 60;

	private static final class Series {
		LocalDate day;
		final TreeMap<Instant, Candle> minutes = new TreeMap<>();
		Long lastVolume;
	}

	private final Sessions sessions;
	private final LongFunction<String> exchangeOf;
	private final Clock clock;
	private final Map<Long, Series> series = new ConcurrentHashMap<>();

	/** @param exchangeOf an instrument token's exchange, or null when it is not on the list */
	public LiveCandles(Sessions sessions, LongFunction<String> exchangeOf, Clock clock) {
		this.sessions = sessions;
		this.exchangeOf = exchangeOf;
		this.clock = clock;
	}

	@Override
	public void accept(Tick tick) {
		BigDecimal price = tick.lastPrice();
		if (price == null || price.signum() <= 0) {
			return;
		}
		String exchange = exchangeOf.apply(tick.token());
		if (exchange == null) {
			return;
		}
		Instant at = tick.at();
		Instant minute = sessions.bucket(exchange, Interval.MINUTE, at);
		if (minute == null) {
			return;
		}
		LocalDate day = LocalDate.ofInstant(at, sessions.zone());
		Series s = series.computeIfAbsent(tick.token(), t -> new Series());
		synchronized (s) {
			if (s.day == null || day.isAfter(s.day)) {
				s.day = day;
				s.minutes.clear();
				s.lastVolume = null;
			} else if (day.isBefore(s.day)) {
				return; // a late tick of an earlier day
			}
			long traded = 0;
			if (tick.volume() != null) {
				if (s.lastVolume != null && tick.volume() >= s.lastVolume) {
					traded = tick.volume() - s.lastVolume;
				}
				s.lastVolume = tick.volume();
			}
			Candle old = s.minutes.get(minute);
			Candle next = old == null
					? new Candle(minute.getEpochSecond(), price, price, price, price, traded, tick.oi())
					: new Candle(old.time(), old.open(), old.high().max(price), old.low().min(price), price,
							old.volume() + traded, tick.oi() != null ? tick.oi() : old.oi());
			s.minutes.put(minute, next);
			while (s.minutes.size() > MAX_MINUTES) {
				s.minutes.pollFirstEntry();
			}
		}
	}

	/** Today's live candles of {@code interval} (not DAY), oldest first. */
	public List<Candle> candles(long token, String exchange, Interval interval) {
		Series s = series.get(token);
		if (s == null || interval.isDay()) {
			return List.of();
		}
		List<Candle> minutes;
		synchronized (s) {
			if (!LocalDate.now(clock).equals(s.day)) {
				return List.of();
			}
			minutes = List.copyOf(s.minutes.values());
		}
		if (interval == Interval.MINUTE) {
			return minutes;
		}
		List<Candle> out = new ArrayList<>();
		Candle current = null;
		for (Candle m : minutes) {
			long bucket = sessions.bucket(exchange, interval, Instant.ofEpochSecond(m.time())).getEpochSecond();
			if (current != null && current.time() == bucket) {
				current = new Candle(bucket, current.open(), current.high().max(m.high()), current.low().min(m.low()),
						m.close(), current.volume() + m.volume(), m.oi() != null ? m.oi() : current.oi());
			} else {
				if (current != null) {
					out.add(current);
				}
				current = new Candle(bucket, m.open(), m.high(), m.low(), m.close(), m.volume(), m.oi());
			}
		}
		if (current != null) {
			out.add(current);
		}
		return out;
	}

	/** The candle of {@code interval} now forming, if the instrument streamed in it. */
	public Optional<Candle> forming(long token, String exchange, Interval interval) {
		List<Candle> all = candles(token, exchange, interval);
		return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
	}

	/** Drops earlier days' series (hourly). */
	@Scheduled(cron = "0 0 * * * *")
	public void evictOldDays() {
		LocalDate today = LocalDate.now(clock);
		series.entrySet().removeIf(e -> {
			synchronized (e.getValue()) {
				return e.getValue().day == null || e.getValue().day.isBefore(today);
			}
		});
	}
}
