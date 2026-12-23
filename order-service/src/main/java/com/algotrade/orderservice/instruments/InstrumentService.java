package com.algotrade.orderservice.instruments;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.Brokers;
import com.algotrade.orderservice.broker.InstrumentSource;
import com.algotrade.orderservice.broker.ListedInstrument;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.instruments.InstrumentStore.Loaded;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Search each broker's own instrument list, and keep it current. Every broker's list is its own:
 * loaded from that broker ({@link InstrumentSource}), saved under its code, and asked only for that
 * broker's plans. Paper uses the list of its price feed's broker.
 * <ul>
 *   <li>The list is loaded with the searching trader's own broker login, in the background: the
 *       first search after the broker's new list is out ({@link InstrumentProperties#freshFrom()},
 *       08:30 IST) starts it, and the old list answers until the new one is in.</li>
 *   <li>"Load now" ({@link #refresh}) starts it at once, unless a load is running or the list was
 *       loaded in the last {@link #RELOAD_GAP}.</li>
 *   <li>A list that arrives broken or far too short is not saved: the old one stays.</li>
 * </ul>
 * A broker switched off here has no list to load.
 */
@Service
public class InstrumentService {

	static final Duration RELOAD_GAP = Duration.ofMinutes(10);
	static final int MAX_LIMIT = 50;
	private static final Pattern WITH_EXCHANGE = Pattern.compile("^([A-Z]{2,6}):(.*)$");
	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");
	private static final Pattern NOT_ALLOWED = Pattern.compile("[^A-Z0-9&_.\\-]");
	private static final int MAX_WORDS = 4;
	private static final Logger log = LoggerFactory.getLogger(InstrumentService.class);

	/** One broker's loading state: a load of one broker never holds up another's. */
	private static final class State {
		final AtomicBoolean loading = new AtomicBoolean();
		volatile String problem;
		volatile Instant failedAt;
	}

	private final InstrumentStore store;
	private final Map<String, InstrumentSource> sources;
	private final Map<String, State> states = new ConcurrentHashMap<>();
	private final Clock clock;
	private final InstrumentProperties properties;
	private final Executor executor;

	@Autowired
	public InstrumentService(InstrumentStore store, ObjectProvider<InstrumentSource> sources, Clock clock,
			InstrumentProperties properties) {
		this(store, sources.orderedStream().toList(), clock, properties, Executors.newVirtualThreadPerTaskExecutor());
	}

	InstrumentService(InstrumentStore store, List<InstrumentSource> sources, Clock clock,
			InstrumentProperties properties, Executor executor) {
		this.store = store;
		this.sources = sources.stream().collect(Collectors.toUnmodifiableMap(
				s -> s.code().toUpperCase(Locale.ROOT), s -> s, (a, b) -> a));
		this.clock = clock;
		this.properties = properties;
		this.executor = executor;
	}

	/**
	 * Instruments on {@code brokerCode}'s list matching {@code text}: every word must be in the symbol
	 * or the name, so "infy", "infosys", "NSE:INFY" and "nifty 24000 ce" all work.
	 */
	public SearchResult search(long userId, String brokerCode, String text, String exchange, Integer limit) {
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

		String code = code(brokerCode);
		refreshIfOld(userId, code);
		LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
		List<InstrumentView> items = sources.containsKey(code)
				? store.search(new InstrumentStore.Query(code, onExchange, words, today, max)) : List.of();
		return new SearchResult(items, status(code));
	}

	/**
	 * What today's list says about {@code instrument} (EXCHANGE:SYMBOL) at {@code brokerCode}, for
	 * the engine. Only today's list counts: lot sizes change and contracts expire. Without it the
	 * load starts with the user's login and the plan waits for it.
	 */
	public Listing listing(long userId, String brokerCode, String instrument) {
		String code = code(brokerCode);
		InstrumentSource source = sources.get(code);
		if (source == null) {
			return new Listing.Unavailable("There is no instrument list for " + brokerCode
					+ " here, so its tick and lot sizes cannot be checked.");
		}
		String name = name(code);
		if (!isFresh(store.loaded(code))) {
			refreshIfOld(userId, code);
		}
		if (!isFresh(store.loaded(code))) {
			State state = state(code);
			String why = state.problem;
			return new Listing.Unavailable(why != null && !state.loading.get()
					? name + "'s instrument list for today could not be loaded: " + why
					: name + "'s instrument list for today is loading; try again in a moment.");
		}
		String text = instrument == null ? "" : instrument;
		int colon = text.indexOf(':');
		Optional<InstrumentView> found = colon < 1 ? Optional.empty()
				: store.find(code, text.substring(0, colon), text.substring(colon + 1));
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

	/** {@code brokerCode}'s list state; an old list starts loading with the user's login. */
	public ListStatus status(long userId, String brokerCode) {
		String code = code(brokerCode);
		refreshIfOld(userId, code);
		return status(code);
	}

	/** "Load now": downloads {@code brokerCode}'s list again in the background with the user's login. */
	public ListStatus refresh(long userId, String brokerCode) {
		String code = code(brokerCode);
		if (!sources.containsKey(code)) {
			throw TradingException.invalid("NO_INSTRUMENT_SOURCE", switchedOff(code));
		}
		Optional<Loaded> loaded = store.loaded(code);
		boolean recent = loaded.isPresent() && loaded.get().at().isAfter(clock.instant().minus(RELOAD_GAP));
		if (!recent) {
			start(userId, code);
		}
		return status(code);
	}

	private void refreshIfOld(long userId, String code) {
		State state = state(code);
		if (!sources.containsKey(code) || state.loading.get()) {
			return;
		}
		Instant now = clock.instant();
		Instant failedAt = state.failedAt;
		if (failedAt != null && now.isBefore(failedAt.plus(properties.retryAfter()))) {
			return; // it failed a moment ago: wait before asking the broker again
		}
		if (!isFresh(store.loaded(code))) {
			start(userId, code);
		}
	}

	private void start(long userId, String code) {
		State state = state(code);
		if (!state.loading.compareAndSet(false, true)) {
			return;
		}
		try {
			executor.execute(() -> load(userId, code, state));
		} catch (RuntimeException e) {
			state.loading.set(false);
			throw e;
		}
	}

	private void load(long userId, String code, State state) {
		InstrumentSource from = sources.get(code);
		try {
			List<ListedInstrument> rows = from.download(userId);
			if (rows.size() < properties.minRows()) {
				fail(state, "The list from " + name(code) + " had only " + rows.size()
						+ " instruments; the previous list is kept.");
				return;
			}
			store.replace(code, rows, userId, clock.instant());
			state.problem = null;
			state.failedAt = null;
			log.info("Instrument list for {} loaded: {} instruments", code, rows.size());
		} catch (BrokerDataException e) {
			fail(state, e.getMessage());
		} catch (RuntimeException e) {
			log.error("Instrument list for {} could not be saved", code, e);
			fail(state, "The instrument list could not be saved; the previous list is kept.");
		} finally {
			state.loading.set(false);
		}
	}

	private void fail(State state, String message) {
		state.problem = message;
		state.failedAt = clock.instant();
	}

	private ListStatus status(String code) {
		Optional<Loaded> loaded = sources.containsKey(code) ? store.loaded(code) : Optional.empty();
		State state = state(code);
		String why = state.problem;
		if (!sources.containsKey(code) && why == null) {
			why = switchedOff(code);
		}
		return new ListStatus(code.isEmpty() ? null : code, loaded.map(Loaded::at).orElse(null),
				loaded.map(Loaded::count).orElse(0), isFresh(loaded), state.loading.get(), why);
	}

	private State state(String code) {
		return states.computeIfAbsent(code, c -> new State());
	}

	private static String code(String brokerCode) {
		return brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
	}

	private static String switchedOff(String code) {
		return code.isEmpty() ? "No broker gives an instrument list here."
				: name(code) + " is switched off in order-service, so its instrument list cannot be loaded.";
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

	private static String name(String code) {
		return Brokers.name(code);
	}
}
