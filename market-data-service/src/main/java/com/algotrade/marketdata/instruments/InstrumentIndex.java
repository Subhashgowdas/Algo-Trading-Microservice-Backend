package com.algotrade.marketdata.instruments;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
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
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.kite.MarketDataException.Reason;
import com.algotrade.marketdata.port.InstrumentCatalog;

/**
 * Kite's instrument list in memory (about 100,000 rows, a few tens of MB), indexed by name, by
 * token, and by underlying and expiry for the option chain. Loaded with the first reader's own
 * Zerodha login, and again once a day after {@code fresh-from}. A failed load keeps the previous
 * list and waits {@code retry-after} before trying again. Search, status and "load now" never wait
 * for a load: it runs in the background and the old list answers until the new one is in.
 */
public class InstrumentIndex implements InstrumentCatalog {

	private static final Logger log = LoggerFactory.getLogger(InstrumentIndex.class);

	/** "Load now" does nothing for a list loaded this recently. */
	static final Duration RELOAD_GAP = Duration.ofMinutes(10);

	private final KiteAccess kite;
	private final KiteHttp http;
	private final MarketDataProperties.Instruments settings;
	private final Clock clock;
	private final Executor loader;
	private final AtomicReference<InstrumentList> current = new AtomicReference<>();
	private final AtomicBoolean loading = new AtomicBoolean();
	private volatile Instant retryAt = Instant.EPOCH;
	private volatile String problem;

	public InstrumentIndex(KiteAccess kite, KiteHttp http, MarketDataProperties.Instruments settings, Clock clock) {
		this(kite, http, settings, clock, Executors.newVirtualThreadPerTaskExecutor());
	}

	public InstrumentIndex(KiteAccess kite, KiteHttp http, MarketDataProperties.Instruments settings, Clock clock,
			Executor loader) {
		this.kite = kite;
		this.http = http;
		this.settings = settings;
		this.clock = clock;
		this.loader = loader;
	}

	@Override
	public InstrumentList ensure(long userId) {
		return ensure(userId, false);
	}

	/** {@code force}: load again even when the list is today's (but not while a failed load waits to retry). */
	private InstrumentList ensure(long userId, boolean force) {
		InstrumentList s = current.get();
		Instant now = clock.instant();
		if (s != null && !force && !stale(s, now)) {
			return s;
		}
		synchronized (this) {
			s = current.get();
			if (s != null && !force && !stale(s, now)) {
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
				InstrumentList loaded = load(userId, now);
				current.set(loaded);
				problem = null;
				return loaded;
			} catch (MarketDataException e) {
				retryAt = now.plus(settings.retryAfter());
				problem = e.getMessage();
				if (s != null) {
					log.warn("Zerodha instrument list not reloaded ({}); the list of {} stays", e.getMessage(), s.loadedAt());
					return s;
				}
				throw e;
			}
		}
	}

	@Override
	public Optional<InstrumentList> loaded() {
		return Optional.ofNullable(current.get());
	}

	@Override
	public ListState state() {
		InstrumentList s = current.get();
		String why = problem;
		if (why == null && !kite.enabled()) {
			why = "Zerodha market data is turned off in market-data-service (app.kite.enabled).";
		}
		return new ListState(s == null ? null : s.loadedAt(), s == null ? 0 : s.count(),
				s != null && !stale(s, clock.instant()), loading.get(), why);
	}

	@Override
	public ListState state(long userId) {
		startIfOld(userId);
		return state();
	}

	@Override
	public ListState refresh(long userId) {
		InstrumentList s = current.get();
		if (s == null || s.loadedAt().isBefore(clock.instant().minus(RELOAD_GAP))) {
			start(userId, true);
		}
		return state();
	}

	@Override
	public List<Instrument> search(long userId, InstrumentList.Query query) {
		startIfOld(userId);
		InstrumentList s = current.get();
		return s == null ? List.of() : s.search(query);
	}

	@Override
	public Optional<Instrument> listed(String name) {
		InstrumentList s = current.get();
		return s == null ? Optional.empty() : Optional.ofNullable(s.byName().get(Instrument.normalize(name)));
	}

	/** A load in the background when the list is missing or old, unless a failed one waits to retry. */
	private void startIfOld(long userId) {
		InstrumentList s = current.get();
		Instant now = clock.instant();
		if (kite.enabled() && (s == null || stale(s, now)) && !now.isBefore(retryAt)) {
			start(userId, false);
		}
	}

	private void start(long userId, boolean force) {
		if (!kite.enabled() || !loading.compareAndSet(false, true)) {
			return;
		}
		try {
			loader.execute(() -> {
				try {
					ensure(userId, force);
				} catch (MarketDataException e) {
					// kept in problem; the old list (if any) answers
				} catch (RuntimeException e) {
					problem = "Zerodha's instrument list could not be read; the previous list is kept.";
					log.error("Zerodha instrument list load failed", e);
				} finally {
					loading.set(false);
				}
			});
		} catch (RuntimeException e) {
			loading.set(false);
			throw e;
		}
	}

	/** @throws MarketDataException NOT_FOUND when Zerodha does not list {@code name} (EXCHANGE:SYMBOL) */
	@Override
	public Instrument require(long userId, String name) {
		Instrument found = ensure(userId).byName().get(Instrument.normalize(name));
		if (found == null) {
			throw MarketDataException.notFound("Zerodha does not list " + name + ".");
		}
		return found;
	}

	@Override
	public Optional<Instrument> byToken(long token) {
		InstrumentList s = current.get();
		return s == null ? Optional.empty() : Optional.ofNullable(s.byToken().get(token));
	}

	/** Underlyings with options on {@code exchange} (NFO, BFO, MCX, CDS, BCD), A to Z. */
	@Override
	public List<String> underlyings(long userId, String exchange) {
		String prefix = exchange.toUpperCase(Locale.ROOT) + "|";
		return ensure(userId).options().keySet().stream().filter(k -> k.startsWith(prefix))
				.map(k -> k.substring(prefix.length())).sorted().toList();
	}

	@Override
	public List<LocalDate> expiries(long userId, String exchange, String underlying) {
		NavigableMap<LocalDate, List<Instrument>> byExpiry = ensure(userId).options().get(key(exchange, underlying));
		if (byExpiry == null) {
			throw MarketDataException.notFound("Zerodha lists no " + exchange + " options on " + underlying + ".");
		}
		return List.copyOf(byExpiry.tailMap(today(), true).keySet());
	}

	@Override
	public List<Instrument> options(long userId, String exchange, String underlying, LocalDate expiry) {
		NavigableMap<LocalDate, List<Instrument>> byExpiry = ensure(userId).options().get(key(exchange, underlying));
		List<Instrument> chain = byExpiry == null ? null : byExpiry.get(expiry);
		if (chain == null || chain.isEmpty()) {
			throw MarketDataException.notFound(
					"Zerodha lists no " + exchange + " " + underlying + " options expiring " + expiry + ".");
		}
		return chain;
	}

	@Override
	public Optional<Instrument> nearestFuture(long userId, String exchange, String underlying, LocalDate from) {
		NavigableMap<LocalDate, Instrument> byExpiry = ensure(userId).futures().get(key(exchange, underlying));
		if (byExpiry == null) {
			return Optional.empty();
		}
		Map.Entry<LocalDate, Instrument> next = byExpiry.ceilingEntry(from);
		return next == null ? Optional.empty() : Optional.of(next.getValue());
	}

	// ---------------------------------------------------------------- loading

	private InstrumentList load(long userId, Instant now) {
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
		InstrumentList snapshot = index(list.rows(), now);
		log.info("Zerodha instrument list loaded: {} instruments, {} left out", snapshot.count(), list.skipped());
		return snapshot;
	}

	/** The list of {@code rows} (the first of a name listed twice stays), as loaded at {@code at}. */
	public static InstrumentList index(List<Instrument> rows, Instant at) {
		Map<String, Instrument> byName = new HashMap<>(rows.size() * 2);
		Map<Long, Instrument> byToken = new HashMap<>(rows.size() * 2);
		Map<String, TreeMap<LocalDate, java.util.ArrayList<Instrument>>> options = new HashMap<>();
		Map<String, TreeMap<LocalDate, Instrument>> futures = new HashMap<>();
		List<Instrument> kept = new java.util.ArrayList<>(rows.size());
		List<String> texts = new java.util.ArrayList<>(rows.size());
		for (Instrument i : rows) {
			if (byName.putIfAbsent(i.instrument(), i) != null) {
				continue; // listed twice: the first stays
			}
			kept.add(i);
			texts.add(InstrumentList.searchText(i));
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
		return new InstrumentList(at, byName.size(), Map.copyOf(byName), Map.copyOf(byToken), Map.copyOf(frozenOptions),
				Map.copyOf(frozenFutures), List.copyOf(kept), List.copyOf(texts));
	}

	private boolean stale(InstrumentList s, Instant now) {
		ZonedDateTime freshFrom = LocalDate.ofInstant(now, clock.getZone()).atTime(settings.freshFrom()).atZone(clock.getZone());
		Instant from = freshFrom.toInstant();
		if (!now.isBefore(from)) {
			return s.loadedAt().isBefore(from);
		}
		// Before today's new list: yesterday's (loaded after yesterday's fresh-from) is still good.
		return s.loadedAt().isBefore(from.minus(Duration.ofDays(1)));
	}

	private LocalDate today() {
		return LocalDate.now(clock);
	}

	static String key(String exchange, String underlying) {
		return Instrument.normalize(exchange) + "|" + Instrument.normalize(underlying);
	}
}
