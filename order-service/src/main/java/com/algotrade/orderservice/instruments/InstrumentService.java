package com.algotrade.orderservice.instruments;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.cache.TtlCache;
import com.algotrade.orderservice.discipline.Listing;
import com.algotrade.orderservice.instruments.InstrumentCatalog.Found;
import com.algotrade.orderservice.instruments.InstrumentDtos.GroupView;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchRequest;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Each broker's own instrument list, as market-data-service keeps it ({@link InstrumentCatalog}): searched
 * to pick what a plan trades, and asked what it says about a plan's instrument (tick, lot, expiry). Paper
 * uses the list of its price feed's broker. Nothing here waits for a load: an old list answers while the
 * new one loads, and a plan that needs today's list waits for it.
 * <p>
 * Lookups by name are kept a few minutes ({@link #KEPT}), so a plan's checks do not call market-data-service
 * each time; only answers from today's list are kept.
 */
@Service
public class InstrumentService {

	static final int MAX_LIMIT = 250;
	static final Duration KEPT = Duration.ofMinutes(5);
	private static final Pattern WITH_EXCHANGE = Pattern.compile("^([A-Z]{2,6}):(.*)$");
	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");
	private static final Pattern GROUP = Pattern.compile("[A-Z0-9_]{2,40}");
	private static final Pattern NOT_ALLOWED = Pattern.compile("[^A-Z0-9&_.\\-]");
	private static final int MAX_WORDS = 4;

	private final InstrumentCatalog catalog;
	private final Clock clock;
	private final TtlCache<String, Found> found;

	public InstrumentService(InstrumentCatalog catalog, Clock clock) {
		this.catalog = catalog;
		this.clock = clock;
		this.found = new TtlCache<>(KEPT, 10_000, f -> f.list() != null && f.list().fresh(), clock);
	}

	/**
	 * Instruments on {@code brokerCode}'s list matching {@code text}: every word must be in the symbol
	 * or the name, so "infy", "infosys", "NSE:INFY" and "nifty 24000 ce" all work. With {@code kinds} or a
	 * ready-made {@code group} the text may be empty: everything of them.
	 */
	public SearchResult search(long userId, String brokerCode, String text, String exchange, Set<InstrumentKind> kinds,
			String group, Integer limit) {
		String query = text == null ? "" : text.trim().toUpperCase(Locale.ROOT);
		String onExchange = exchange == null || exchange.isBlank() ? null : exchange.trim().toUpperCase(Locale.ROOT);
		Matcher prefixed = WITH_EXCHANGE.matcher(query);
		if (prefixed.matches()) {
			onExchange = onExchange == null ? prefixed.group(1) : onExchange;
			query = prefixed.group(2);
		}
		if (onExchange != null && !EXCHANGE.matcher(onExchange).matches()) {
			throw new TradingException(TradingError.INVALID_EXCHANGE, "An exchange is 2-6 letters, e.g. NSE.");
		}
		List<String> words = new ArrayList<>();
		for (String word : query.split("\\s+")) {
			String clean = NOT_ALLOWED.matcher(word).replaceAll("");
			if (!clean.isEmpty() && words.size() < MAX_WORDS) {
				words.add(clean.length() > 40 ? clean.substring(0, 40) : clean);
			}
		}
		Set<InstrumentKind> only = kinds == null ? Set.of() : kinds;
		String from = group == null || group.isBlank() ? null : group.trim().toUpperCase(Locale.ROOT);
		if (from != null && !GROUP.matcher(from).matches()) {
			throw new TradingException(TradingError.INVALID_QUERY, "A ready-made list is named by its code, e.g. NIFTY_50.");
		}
		if (words.isEmpty() && only.isEmpty() && from == null) {
			throw new TradingException(TradingError.INVALID_QUERY, "Type a symbol or a company name, e.g. INFY.");
		}
		int max = limit == null ? 20 : Math.clamp(limit, 1, MAX_LIMIT);
		String code = code(brokerCode);
		if (code.isEmpty()) {
			return new SearchResult(List.of(), noList(code));
		}
		try {
			return catalog.search(userId, code, new SearchRequest(words, onExchange, only, from, max));
		} catch (BrokerDataException e) {
			return new SearchResult(List.of(), unreadable(code, e));
		}
	}

	/** The ready-made lists to add from; none while market-data-service cannot answer. */
	public List<GroupView> groups(String brokerCode) {
		String code = code(brokerCode);
		try {
			return code.isEmpty() ? List.of() : catalog.groups(code);
		} catch (BrokerDataException e) {
			return List.of();
		}
	}

	/**
	 * What today's list says about {@code instrument} (EXCHANGE:SYMBOL) at {@code brokerCode}, for
	 * the engine. Only today's list counts: lot sizes change and contracts expire. Without it the
	 * load starts with the user's login and the plan waits for it.
	 */
	public Listing listing(long userId, String brokerCode, String instrument) {
		String code = code(brokerCode);
		if (code.isEmpty()) {
			return new Listing.Unavailable("There is no instrument list for " + brokerCode
					+ " here, so its tick and lot sizes cannot be checked.");
		}
		String name = BrokerProfile.name(code);
		String wanted = instrument == null ? "" : instrument.trim().toUpperCase(Locale.ROOT);
		Found answer;
		try {
			answer = found.get(code + "|" + wanted, key -> catalog.find(userId, code, wanted));
		} catch (BrokerDataException e) {
			return new Listing.Unavailable(name + "'s instrument list could not be read: " + e.getMessage());
		}
		ListStatus list = answer.list();
		if (list == null || !list.fresh()) {
			String why = list == null ? null : list.problem();
			return new Listing.Unavailable(why != null && !list.loading()
					? name + "'s instrument list for today could not be loaded: " + why
					: name + "'s instrument list for today is loading; try again in a moment.");
		}
		InstrumentView item = answer.item();
		if (item == null) {
			return new Listing.NotListed(instrument + " is not on " + name + "'s list of instruments.");
		}
		if (item.kind() == InstrumentKind.COMMODITY) {
			return new Listing.NotListed(instrument + " is the commodity's own name; what is traded now is " + item.contract() + ".");
		}
		LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
		if (item.expiry() != null && item.expiry().isBefore(today)) {
			return new Listing.NotListed(instrument + " expired on " + item.expiry() + ".");
		}
		return new Listing.Listed(name, item.tickSize(), item.lotSize(), item.expiry());
	}

	/**
	 * One instrument by its exact exchange and symbol on {@code brokerCode}'s list as it is, expired or
	 * not (no load is started); empty when the list does not have it or cannot be read.
	 */
	public Optional<InstrumentView> find(String brokerCode, String exchange, String symbol) {
		String code = code(brokerCode);
		String wanted = (exchange + ":" + symbol).toUpperCase(Locale.ROOT);
		if (code.isEmpty()) {
			return Optional.empty();
		}
		try {
			return Optional.ofNullable(found.get(code + "|" + wanted, key -> catalog.find(null, code, wanted)).item());
		} catch (BrokerDataException e) {
			return Optional.empty();
		}
	}

	/** {@code brokerCode}'s list state; an old list starts loading with the user's login. */
	public ListStatus status(long userId, String brokerCode) {
		String code = code(brokerCode);
		if (code.isEmpty()) {
			return noList(code);
		}
		try {
			return catalog.status(userId, code);
		} catch (BrokerDataException e) {
			return unreadable(code, e);
		}
	}

	/** "Load now": downloads {@code brokerCode}'s list again in the background with the user's login. */
	public ListStatus refresh(long userId, String brokerCode) {
		String code = code(brokerCode);
		if (code.isEmpty()) {
			throw new TradingException(TradingError.NO_INSTRUMENT_SOURCE, noList(code).problem());
		}
		try {
			return catalog.refresh(userId, code);
		} catch (BrokerDataException e) {
			throw new TradingException(TradingError.NO_INSTRUMENT_SOURCE, e.getMessage());
		}
	}

	private static ListStatus noList(String code) {
		return new ListStatus(code.isEmpty() ? null : code, null, 0, false, false,
				"No broker gives an instrument list here.");
	}

	private static ListStatus unreadable(String code, BrokerDataException e) {
		return new ListStatus(code, null, 0, false, false, e.getMessage());
	}

	private static String code(String brokerCode) {
		return brokerCode == null ? "" : brokerCode.trim().toUpperCase(Locale.ROOT);
	}
}
