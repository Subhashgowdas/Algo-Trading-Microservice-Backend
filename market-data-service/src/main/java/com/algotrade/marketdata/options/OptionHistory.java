package com.algotrade.marketdata.options;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.options.OptionChainService.Window;
import com.algotrade.marketdata.port.CandleHistory;

/**
 * How a chain went through the last session: open interest, put-call ratio, max pain, the at-the-money volatility
 * and the straddle's premium, every five minutes. The broker has no history of a chain, but it has the candles
 * (with open interest) of each contract, and all of it follows from those.
 * <p>
 * A chain is some forty contracts, a request each, so {@link #of} never waits: it
 * answers what it has with how far the reading is, and reads in the background; an answer older than
 * {@code history-for} is read again the same way, the old one staying until then.
 */
public class OptionHistory {

	private static final Logger log = LoggerFactory.getLogger(OptionHistory.class);

	static final Interval INTERVAL = Interval.FIVE_MINUTE;
	/** Holidays and weekends: the last session is within this many days. */
	static final int LOOK_BACK_DAYS = 7;
	static final Duration RETRY_AFTER = Duration.ofSeconds(30);
	/** Chains kept; the one asked for longest ago goes first. */
	private static final int MOST_KEPT = 20;
	/** A strangle's legs are this many strikes from the money. */
	private static final int STRANGLE_STRIKES = 2;

	/** The open interest of one strike at every time. */
	public record StrikeOi(BigDecimal strike, List<Long> callOi, List<Long> putOi) {}

	/**
	 * Every list has one value for each of {@code times} (epoch seconds); null where it is not known.
	 *
	 * @param atmIv    in percent, at the strike nearest the spot of that moment
	 * @param straddle the premium of the call and the put at that strike
	 * @param strangle the same, two strikes away on each side
	 */
	public record Series(LocalDate day, List<Long> times, List<BigDecimal> spot, List<Long> callOi, List<Long> putOi,
			List<Double> pcr, List<BigDecimal> maxPain, List<Double> atmIv, List<BigDecimal> straddle,
			List<BigDecimal> strangle, List<StrikeOi> strikes) {}

	/**
	 * @param series  null until it has been read once
	 * @param read    contracts read so far, of {@code of}, while {@code loading}
	 * @param problem why the last reading failed, or null
	 */
	public record View(String exchange, String underlying, LocalDate expiry, Series series, Instant at, boolean loading,
			int read, int of, String problem) {}

	private static final class Kept {
		volatile Series series;
		volatile Instant at;
		volatile Instant failedAt;
		volatile String problem;
		volatile boolean loading;
		volatile int read;
		volatile int of;
		volatile Instant askedAt;

		Kept(Instant askedAt) {
			this.askedAt = askedAt;
		}
	}

	private final CandleHistory history;
	private final MarketDataProperties.Options settings;
	private final Executor worker;
	private final Clock clock;
	private final Map<String, Kept> kept = new ConcurrentHashMap<>();

	/** @param worker runs the reads one after another, as background work */
	public OptionHistory(CandleHistory history, MarketDataProperties.Options settings, Executor worker, Clock clock) {
		this.history = history;
		this.settings = settings;
		this.worker = worker;
		this.clock = clock;
	}

	/** The history of the strikes of {@code window}, as far as it is known now. */
	public View of(long userId, Window window) {
		Instant now = clock.instant();
		Kept entry = kept.computeIfAbsent(key(window), k -> new Kept(now));
		entry.askedAt = now;
		synchronized (entry) {
			boolean old = entry.at == null || now.isAfter(entry.at.plus(settings.historyFor()));
			boolean resting = entry.failedAt != null && now.isBefore(entry.failedAt.plus(RETRY_AFTER));
			if (old && !resting && !entry.loading) {
				entry.loading = true;
				entry.read = 0;
				entry.of = window.legs().size() + 1;
				worker.execute(() -> load(userId, window, entry));
			}
		}
		forget();
		return new View(window.exchange(), window.underlying(), window.expiry(), entry.series, entry.at, entry.loading,
				entry.read, entry.of, entry.problem);
	}

	private static String key(Window w) {
		return w.exchange() + "|" + w.underlying() + "|" + w.expiry() + "|" + w.strikes();
	}

	private void forget() {
		if (kept.size() > MOST_KEPT) {
			kept.entrySet().stream().filter(e -> !e.getValue().loading)
					.min(Comparator.comparing(e -> e.getValue().askedAt)).ifPresent(e -> kept.remove(e.getKey()));
		}
	}

	private void load(long userId, Window window, Kept entry) {
		try {
			List<Candle> spot = lastSession(candles(userId, window.spot(), today().minusDays(LOOK_BACK_DAYS)));
			entry.read = 1;
			if (spot.isEmpty()) {
				throw MarketDataException.notFound("No candles of " + window.spot().instrument() + " in the last days.");
			}
			LocalDate day = dayOf(spot.getFirst());
			Map<BigDecimal, List<Candle>> calls = new TreeMap<>();
			Map<BigDecimal, List<Candle>> puts = new TreeMap<>();
			for (Instrument leg : window.legs()) {
				(leg.isCall() ? calls : puts).put(leg.strike(), candles(userId, leg, day));
				entry.read++;
			}
			entry.series = series(window, day, spot, calls, puts);
			entry.at = clock.instant();
			entry.problem = null;
			entry.failedAt = null;
		} catch (MarketDataException e) {
			failed(entry, e.getMessage());
		} catch (RuntimeException e) {
			log.warn("History of {} {} not read", window.underlying(), window.expiry(), e);
			failed(entry, "The history could not be read.");
		} finally {
			entry.loading = false;
		}
	}

	private void failed(Kept entry, String problem) {
		entry.problem = problem;
		entry.failedAt = clock.instant();
	}

	private List<Candle> candles(long userId, Instrument instrument, LocalDate from) {
		return history.candles(userId, instrument.instrument(), INTERVAL, from.atStartOfDay(),
				null, false).candles();
	}

	private LocalDate today() {
		return LocalDate.ofInstant(clock.instant(), clock.getZone());
	}

	private LocalDate dayOf(Candle candle) {
		return LocalDate.ofInstant(Instant.ofEpochSecond(candle.time()), clock.getZone());
	}

	private List<Candle> lastSession(List<Candle> candles) {
		if (candles.isEmpty()) {
			return candles;
		}
		LocalDate last = dayOf(candles.getLast());
		return candles.stream().filter(c -> dayOf(c).equals(last)).toList();
	}

	// ---------------------------------------------------------------- the series

	/** One side of a strike as it is walked through the session: its last known price and open interest. */
	private static final class Walk {
		private final Iterator<Candle> candles;
		private Candle next;
		private Candle last;

		Walk(List<Candle> candles) {
			this.candles = candles == null ? List.<Candle>of().iterator() : candles.iterator();
			this.next = this.candles.hasNext() ? this.candles.next() : null;
		}

		void to(long time) {
			while (next != null && next.time() <= time) {
				last = next;
				next = candles.hasNext() ? candles.next() : null;
			}
		}

		BigDecimal price() {
			return last == null ? null : last.close();
		}

		Long oi() {
			return last == null ? null : last.oi();
		}
	}

	private record Pair(BigDecimal strike, Walk call, Walk put) {}

	private Series series(Window window, LocalDate day, List<Candle> spot, Map<BigDecimal, List<Candle>> calls,
			Map<BigDecimal, List<Candle>> puts) {
		List<BigDecimal> strikes = Instrument.strikes(window.legs());
		List<Pair> pairs = strikes.stream().map(k -> new Pair(k, new Walk(calls.get(k)), new Walk(puts.get(k)))).toList();
		Instant expiresAt = settings.expiresAt(window.exchange(), window.underlying(), window.expiry(), clock.getZone());

		int n = spot.size();
		var out = new Series(day, new ArrayList<>(n), new ArrayList<>(n), new ArrayList<>(n), new ArrayList<>(n),
				new ArrayList<>(n), new ArrayList<>(n), new ArrayList<>(n), new ArrayList<>(n), new ArrayList<>(n),
				strikes.stream().map(k -> new StrikeOi(k, new ArrayList<>(n), new ArrayList<>(n))).toList());
		for (Candle at : spot) {
			pairs.forEach(p -> {
				p.call().to(at.time());
				p.put().to(at.time());
			});
			// A candle is known at its end.
			double years = Black76.years(Instant.ofEpochSecond(at.time()).plusSeconds(INTERVAL.minutes() * 60L), expiresAt);
			add(out, at, pairs, OptionChainService.nearest(strikes, at.close()), years);
		}
		return out;
	}

	private void add(Series out, Candle at, List<Pair> pairs, int atm, double years) {
		out.times().add(at.time());
		out.spot().add(at.close());
		Map<BigDecimal, long[]> oi = new HashMap<>();
		Long callOi = null;
		Long putOi = null;
		for (int i = 0; i < pairs.size(); i++) {
			Pair pair = pairs.get(i);
			Long c = pair.call().oi();
			Long p = pair.put().oi();
			out.strikes().get(i).callOi().add(c);
			out.strikes().get(i).putOi().add(p);
			callOi = plus(callOi, c);
			putOi = plus(putOi, p);
			oi.put(pair.strike(), new long[] { c == null ? 0 : c, p == null ? 0 : p });
		}
		out.callOi().add(callOi);
		out.putOi().add(putOi);
		out.pcr().add(callOi == null || putOi == null || callOi == 0 ? null : OptionChainService.round((double) putOi / callOi, 2));
		out.maxPain().add(callOi == null && putOi == null ? null : MaxPain.of(oi));
		Pair money = pairs.get(atm);
		out.straddle().add(premium(money.call().price(), money.put().price()));
		out.strangle().add(atm < STRANGLE_STRIKES || atm + STRANGLE_STRIKES >= pairs.size() ? null
				: premium(pairs.get(atm + STRANGLE_STRIKES).call().price(), pairs.get(atm - STRANGLE_STRIKES).put().price()));
		out.atmIv().add(volatility(money, years));
	}

	private Double volatility(Pair money, double years) {
		BigDecimal call = money.call().price();
		BigDecimal put = money.put().price();
		if (call == null || put == null || years <= 0) {
			return null;
		}
		Double iv = Black76.impliedVol(call.doubleValue(), put.doubleValue(), money.strike().doubleValue(), years,
				settings.riskFreeRate());
		return iv == null ? null : OptionChainService.round(iv * 100, 2);
	}

	private static BigDecimal premium(BigDecimal call, BigDecimal put) {
		return call == null || put == null ? null : call.add(put);
	}

	private static Long plus(Long sum, Long part) {
		return part == null ? sum : sum == null ? part : Long.valueOf(sum + part);
	}
}
