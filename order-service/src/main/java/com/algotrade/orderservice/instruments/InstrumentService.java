package com.algotrade.orderservice.instruments;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.InstrumentSource;
import com.algotrade.orderservice.broker.ListedInstrument;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.instruments.InstrumentStore.Loaded;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Search the broker's instrument list, and keep it current.
 * <ul>
 *   <li>The list is loaded with the searching trader's own broker login, in the background: the
 *       first search after the broker's new list is out ({@link InstrumentProperties#freshFrom()},
 *       08:30 IST) starts it, and the old list answers until the new one is in.</li>
 *   <li>"Load now" ({@link #refresh}) starts it at once, unless a load is running or the list was
 *       loaded in the last {@link #RELOAD_GAP}.</li>
 *   <li>A list that arrives broken or far too short is not saved: the old one stays.</li>
 * </ul>
 * Today the list is Zerodha's: with Zerodha switched off there is no list to load.
 */
@Service
public class InstrumentService {

	static final Duration RELOAD_GAP = Duration.ofMinutes(10);
	static final int MAX_LIMIT = 50;
	private static final String FALLBACK_BROKER = "ZERODHA";
	private static final Pattern WITH_EXCHANGE = Pattern.compile("^([A-Z]{2,6}):(.*)$");
	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");
	private static final Pattern NOT_ALLOWED = Pattern.compile("[^A-Z0-9&_.\\-]");
	private static final int MAX_WORDS = 4;
	private static final Logger log = LoggerFactory.getLogger(InstrumentService.class);

	private final InstrumentStore store;
	private final Optional<InstrumentSource> source;
	private final Clock clock;
	private final InstrumentProperties properties;
	private final Executor executor;
	private final AtomicBoolean loading = new AtomicBoolean();
	private volatile String problem;
	private volatile Instant failedAt;

	@Autowired
	public InstrumentService(InstrumentStore store, ObjectProvider<InstrumentSource> sources, Clock clock,
			InstrumentProperties properties) {
		this(store, sources.orderedStream().findFirst(), clock, properties,
				Executors.newVirtualThreadPerTaskExecutor());
	}

	InstrumentService(InstrumentStore store, Optional<InstrumentSource> source, Clock clock,
			InstrumentProperties properties, Executor executor) {
		this.store = store;
		this.source = source;
		this.clock = clock;
		this.properties = properties;
		this.executor = executor;
	}

	/**
	 * Instruments matching {@code text}: every word must be in the symbol or the name, so
	 * "infy", "infosys", "NSE:INFY" and "nifty 24000 ce" all work.
	 */
	public SearchResult search(long userId, String text, String exchange, Integer limit) {
		String query = text == null ? "" : text.trim().toUpperCase(Locale.ROOT);
		String onExchange = exchange == null || exchange.isBlank() ? null : exchange.trim().toUpperCase(Locale.ROOT);
		Matcher prefixed = WITH_EXCHANGE.matcher(query);
		if (prefixed.matches()) {
			onExchange = onExchange == null ? prefixed.group(1) : onExchange;
			query = prefixed.group(2);
		}
		if (onExchange != null && !EXCHANGE.matcher(onExchange).matches()) {
			throw TradingException.invalid("INVALID_EXCHANGE", "An exchange is 2-6 letters, e.g. NSE.");
		}
		List<String> words = new ArrayList<>();
		for (String word : query.split("\\s+")) {
			String clean = NOT_ALLOWED.matcher(word).replaceAll("");
			if (!clean.isEmpty() && words.size() < MAX_WORDS) {
				words.add(clean.length() > 40 ? clean.substring(0, 40) : clean);
			}
		}
		if (words.isEmpty()) {
			throw TradingException.invalid("INVALID_QUERY", "Type a symbol or a company name, e.g. INFY.");
		}
		int max = limit == null ? 20 : Math.clamp(limit, 1, MAX_LIMIT);

		refreshIfOld(userId);
		LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
		List<InstrumentView> items = store.search(new InstrumentStore.Query(brokerCode(), onExchange, words, today, max));
		return new SearchResult(items, status());
	}

	/**
	 * What today's list says about {@code instrument} (EXCHANGE:SYMBOL) at {@code brokerCode}, for
	 * the engine. Only today's list counts: lot sizes change and contracts expire. Without it the
	 * load starts with the user's login and the plan waits for it.
	 */
	public Listing listing(long userId, String brokerCode, String instrument) {
		if (source.isEmpty() || !source.get().code().equals(brokerCode)) {
			return new Listing.Unavailable("There is no instrument list for " + brokerCode
					+ " here, so its tick and lot sizes cannot be checked.");
		}
		String name = name(source.get());
		if (!isFresh(store.loaded(brokerCode))) {
			refreshIfOld(userId);
		}
		if (!isFresh(store.loaded(brokerCode))) {
			String why = problem;
			return new Listing.Unavailable(why != null && !loading.get()
					? name + "'s instrument list for today could not be loaded: " + why
					: name + "'s instrument list for today is loading; try again in a moment.");
		}
		String text = instrument == null ? "" : instrument;
		int colon = text.indexOf(':');
		Optional<InstrumentView> found = colon < 1 ? Optional.empty()
				: store.find(brokerCode, text.substring(0, colon), text.substring(colon + 1));
		if (found.isEmpty()) {
			return new Listing.NotListed(instrument + " is not on " + name + "'s list of instruments.");
		}
		InstrumentView item = found.get();
		LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
		if (item.expiry() != null && item.expiry().isBefore(today)) {
			return new Listing.NotListed(instrument + " expired on " + item.expiry() + ".");
		}
		return new Listing.Listed(name, item.tickSize(), item.lotSize(), item.expiry());
	}

	/** The list's state; an old list starts loading with the user's login. */
	public ListStatus status(long userId) {
		refreshIfOld(userId);
		return status();
	}

	/** "Load now": downloads the list again in the background with the user's login. */
	public ListStatus refresh(long userId) {
		if (source.isEmpty()) {
			throw TradingException.invalid("NO_INSTRUMENT_SOURCE",
					"Zerodha is switched off in order-service, so its instrument list cannot be loaded.");
		}
		Optional<Loaded> loaded = store.loaded(brokerCode());
		boolean recent = loaded.isPresent() && loaded.get().at().isAfter(clock.instant().minus(RELOAD_GAP));
		if (!recent) {
			start(userId);
		}
		return status();
	}

	private void refreshIfOld(long userId) {
		if (source.isEmpty() || loading.get()) {
			return;
		}
		Instant now = clock.instant();
		if (failedAt != null && now.isBefore(failedAt.plus(properties.retryAfter()))) {
			return; // it failed a moment ago: wait before asking the broker again
		}
		if (!isFresh(store.loaded(brokerCode()))) {
			start(userId);
		}
	}

	private void start(long userId) {
		if (!loading.compareAndSet(false, true)) {
			return;
		}
		try {
			executor.execute(() -> load(userId));
		} catch (RuntimeException e) {
			loading.set(false);
			throw e;
		}
	}

	private void load(long userId) {
		InstrumentSource from = source.orElseThrow();
		try {
			List<ListedInstrument> rows = from.download(userId);
			if (rows.size() < properties.minRows()) {
				fail("The list from " + name(from) + " had only " + rows.size() + " instruments; the previous list is kept.");
				return;
			}
			store.replace(from.code(), rows, userId, clock.instant());
			problem = null;
			failedAt = null;
			log.info("Instrument list for {} loaded: {} instruments", from.code(), rows.size());
		} catch (BrokerDataException e) {
			fail(e.getMessage());
		} catch (RuntimeException e) {
			log.error("Instrument list for {} could not be saved", from.code(), e);
			fail("The instrument list could not be saved; the previous list is kept.");
		} finally {
			loading.set(false);
		}
	}

	private void fail(String message) {
		problem = message;
		failedAt = clock.instant();
	}

	private ListStatus status() {
		Optional<Loaded> loaded = store.loaded(brokerCode());
		String why = problem;
		if (source.isEmpty() && why == null) {
			why = "Zerodha is switched off in order-service, so its instrument list cannot be loaded.";
		}
		return new ListStatus(brokerCode(), loaded.map(Loaded::at).orElse(null), loaded.map(Loaded::count).orElse(0),
				isFresh(loaded), loading.get(), why);
	}

	/** Loaded since the latest {@code freshFrom} (08:30 IST): today's list once it is out, else yesterday's. */
	private boolean isFresh(Optional<Loaded> loaded) {
		if (loaded.isEmpty()) {
			return false;
		}
		ZonedDateTime now = ZonedDateTime.now(clock);
		ZonedDateTime out = now.with(properties.freshFrom());
		if (out.isAfter(now)) {
			out = out.minusDays(1);
		}
		return !loaded.get().at().isBefore(out.toInstant());
	}

	private String brokerCode() {
		return source.map(InstrumentSource::code).orElse(FALLBACK_BROKER);
	}

	private static String name(InstrumentSource source) {
		return "ZERODHA".equals(source.code()) ? "Zerodha" : source.code();
	}
}
