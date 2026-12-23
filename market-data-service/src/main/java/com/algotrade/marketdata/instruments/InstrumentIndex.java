package com.algotrade.marketdata.instruments;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.kite.MarketDataException.Reason;

/**
 * Kite's instrument list in memory (about 100,000 rows, a few tens of MB), indexed by name, by
 * token, and by underlying and expiry for the option chain. Loaded with the first reader's own
 * Zerodha login, and again once a day after {@code fresh-from}. A failed load keeps the previous
 * list and waits {@code retry-after} before trying again.
 */
public class InstrumentIndex {

	private static final Logger log = LoggerFactory.getLogger(InstrumentIndex.class);

	/** One loaded list. Option and future maps are keyed {@code EXCHANGE|UNDERLYING}. */
	public record Snapshot(Instant loadedAt, int count, Map<String, Instrument> byName, Map<Long, Instrument> byToken,
			Map<String, NavigableMap<LocalDate, List<Instrument>>> options,
			Map<String, NavigableMap<LocalDate, Instrument>> futures) {}

	private final KiteAccess kite;
	private final KiteHttp http;
	private final MarketDataProperties.Instruments settings;
	private final Clock clock;
	private final AtomicReference<Snapshot> current = new AtomicReference<>();
	private volatile Instant retryAt = Instant.EPOCH;

	public InstrumentIndex(KiteAccess kite, KiteHttp http, MarketDataProperties.Instruments settings, Clock clock) {
		this.kite = kite;
		this.http = http;
		this.settings = settings;
		this.clock = clock;
	}

	/** The list, loading it first when there is none or it is yesterday's. */
	public Snapshot ensure(long userId) {
		Snapshot s = current.get();
		Instant now = clock.instant();
		if (s != null && !stale(s, now)) {
			return s;
		}
		synchronized (this) {
			s = current.get();
			if (s != null && !stale(s, now)) {
				return s;
			}
			if (now.isBefore(retryAt)) {
				if (s != null) {
					return s;
				}
				throw new MarketDataException(Reason.UNAVAILABLE,
						"Zerodha's instrument list could not be loaded a moment ago; it is tried again shortly.");
			}
			try {
				Snapshot loaded = load(userId, now);
				current.set(loaded);
				return loaded;
			} catch (MarketDataException e) {
				retryAt = now.plus(settings.retryAfter());
				if (s != null) {
					log.warn("Zerodha instrument list not reloaded ({}); the list of {} stays", e.getMessage(), s.loadedAt());
					return s;
				}
				throw e;
			}
		}
	}

	/** The list as loaded, without loading (status). */
	public Optional<Snapshot> loaded() {
		return Optional.ofNullable(current.get());
	}

	/** @throws MarketDataException NOT_FOUND when Zerodha does not list {@code name} (EXCHANGE:SYMBOL) */
	public Instrument require(long userId, String name) {
		Instrument found = ensure(userId).byName().get(normalize(name));
		if (found == null) {
			throw MarketDataException.notFound("Zerodha does not list " + name + ".");
		}
		return found;
	}

	public Optional<Instrument> byToken(long token) {
		Snapshot s = current.get();
		return s == null ? Optional.empty() : Optional.ofNullable(s.byToken().get(token));
	}

	/** Underlyings with options on {@code exchange} (NFO, BFO, MCX, CDS, BCD), A to Z. */
	public List<String> underlyings(long userId, String exchange) {
		String prefix = exchange.toUpperCase(Locale.ROOT) + "|";
		return ensure(userId).options().keySet().stream().filter(k -> k.startsWith(prefix))
				.map(k -> k.substring(prefix.length())).sorted().toList();
	}

	/** Expiries from today on, nearest first. */
	public List<LocalDate> expiries(long userId, String exchange, String underlying) {
		NavigableMap<LocalDate, List<Instrument>> byExpiry = ensure(userId).options().get(key(exchange, underlying));
		if (byExpiry == null) {
			throw MarketDataException.notFound("Zerodha lists no " + exchange + " options on " + underlying + ".");
		}
		return List.copyOf(byExpiry.tailMap(today(), true).keySet());
	}

	/** The expiry's calls and puts, by strike then CE before PE. */
	public List<Instrument> options(long userId, String exchange, String underlying, LocalDate expiry) {
		NavigableMap<LocalDate, List<Instrument>> byExpiry = ensure(userId).options().get(key(exchange, underlying));
		List<Instrument> chain = byExpiry == null ? null : byExpiry.get(expiry);
		if (chain == null || chain.isEmpty()) {
			throw MarketDataException.notFound(
					"Zerodha lists no " + exchange + " " + underlying + " options expiring " + expiry + ".");
		}
		return chain;
	}

	/** The future of {@code underlying} on {@code exchange} expiring on or after {@code from}. */
	public Optional<Instrument> nearestFuture(long userId, String exchange, String underlying, LocalDate from) {
		NavigableMap<LocalDate, Instrument> byExpiry = ensure(userId).futures().get(key(exchange, underlying));
		if (byExpiry == null) {
			return Optional.empty();
		}
		Map.Entry<LocalDate, Instrument> next = byExpiry.ceilingEntry(from);
		return next == null ? Optional.empty() : Optional.of(next.getValue());
	}

	public static String normalize(String name) {
		return name == null ? "" : name.trim().toUpperCase(Locale.ROOT);
	}

	// ---------------------------------------------------------------- loading

	private Snapshot load(long userId, Instant now) {
		AtomicReference<InstrumentCsv.Parsed> parsed = new AtomicReference<>();
		kite.with(userId, session -> {
			http.instruments(session, body -> parsed.set(InstrumentCsv.parse(new InputStreamReader(body, StandardCharsets.UTF_8))));
			return null;
		});
		InstrumentCsv.Parsed list = parsed.get();
		if (list == null || list.rows().size() < settings.minRows()) {
			throw new MarketDataException(Reason.UNAVAILABLE, "Zerodha's instrument list looks broken ("
					+ (list == null ? 0 : list.rows().size()) + " rows); the previous one is kept.");
		}
		Snapshot snapshot = index(list.rows(), now);
		log.info("Zerodha instrument list loaded: {} instruments, {} left out", snapshot.count(), list.skipped());
		return snapshot;
	}

	static Snapshot index(List<Instrument> rows, Instant at) {
		Map<String, Instrument> byName = new HashMap<>(rows.size() * 2);
		Map<Long, Instrument> byToken = new HashMap<>(rows.size() * 2);
		Map<String, TreeMap<LocalDate, java.util.ArrayList<Instrument>>> options = new HashMap<>();
		Map<String, TreeMap<LocalDate, Instrument>> futures = new HashMap<>();
		for (Instrument i : rows) {
			if (byName.putIfAbsent(i.instrument(), i) != null) {
				continue; // listed twice: the first stays
			}
			byToken.put(i.token(), i);
			if (i.name() == null || i.expiry() == null) {
				continue;
			}
			if (i.isOption() && i.strike() != null) {
				options.computeIfAbsent(key(i.exchange(), i.name()), k -> new TreeMap<>())
						.computeIfAbsent(i.expiry(), d -> new java.util.ArrayList<>()).add(i);
			} else if (i.isFuture()) {
				futures.computeIfAbsent(key(i.exchange(), i.name()), k -> new TreeMap<>()).putIfAbsent(i.expiry(), i);
			}
		}
		Comparator<Instrument> byStrike = Comparator.comparing(Instrument::strike).thenComparing(i -> i.isCall() ? 0 : 1);
		Map<String, NavigableMap<LocalDate, List<Instrument>>> frozenOptions = new HashMap<>();
		options.forEach((k, byExpiry) -> {
			TreeMap<LocalDate, List<Instrument>> sorted = new TreeMap<>();
			byExpiry.forEach((d, list) -> {
				list.sort(byStrike);
				sorted.put(d, List.copyOf(list));
			});
			frozenOptions.put(k, java.util.Collections.unmodifiableNavigableMap(sorted));
		});
		Map<String, NavigableMap<LocalDate, Instrument>> frozenFutures = new HashMap<>();
		futures.forEach((k, v) -> frozenFutures.put(k, java.util.Collections.unmodifiableNavigableMap(v)));
		return new Snapshot(at, byName.size(), Map.copyOf(byName), Map.copyOf(byToken), Map.copyOf(frozenOptions),
				Map.copyOf(frozenFutures));
	}

	private boolean stale(Snapshot s, Instant now) {
		ZonedDateTime freshFrom = LocalDate.ofInstant(now, clock.getZone()).atTime(settings.freshFrom()).atZone(clock.getZone());
		Instant from = freshFrom.toInstant();
		if (!now.isBefore(from)) {
			return s.loadedAt().isBefore(from);
		}
		// Before today's new list: yesterday's (loaded after yesterday's fresh-from) is still good.
		return s.loadedAt().isBefore(from.minus(java.time.Duration.ofDays(1)));
	}

	private LocalDate today() {
		return LocalDate.now(clock);
	}

	static String key(String exchange, String underlying) {
		return normalize(exchange) + "|" + normalize(underlying);
	}

	/** Distinct strikes of a chain, low to high. */
	public static List<java.math.BigDecimal> strikes(List<Instrument> chain) {
		TreeSet<java.math.BigDecimal> strikes = new TreeSet<>();
		chain.forEach(i -> strikes.add(i.strike()));
		return List.copyOf(strikes);
	}
}
