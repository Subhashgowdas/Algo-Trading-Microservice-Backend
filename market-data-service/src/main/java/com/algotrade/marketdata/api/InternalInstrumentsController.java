package com.algotrade.marketdata.api;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.marketdata.api.InstrumentViews.Found;
import com.algotrade.marketdata.api.InstrumentViews.GroupView;
import com.algotrade.marketdata.api.InstrumentViews.Item;
import com.algotrade.marketdata.api.InstrumentViews.ListStatus;
import com.algotrade.marketdata.api.InstrumentViews.SearchResult;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.feed.BrokerFeed;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentKind;
import com.algotrade.marketdata.instruments.InstrumentSearch;
import com.algotrade.marketdata.instruments.ListState;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.reference.ReferenceLists;
import com.algotrade.security.internal.InternalApiFilter;

/**
 * The broker's instrument list for other AlgoTrade services (order-service), behind the service key
 * ({@link InternalApiFilter}), never from a browser. None of it waits for a load: a missing or old list
 * starts loading in the background with the named user's own login, and the old one answers meanwhile.
 * {@code broker} is the account's; PAPER, or none, is answered as {@link BrokerFeeds} says.
 */
@RestController
@RequestMapping("/internal/v1/instruments")
public class InternalInstrumentsController {

	static final int MAX_LIMIT = 250;
	static final int MAX_WORDS = 4;
	private static final Pattern WORD = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");
	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");
	private static final Pattern GROUP = Pattern.compile("[A-Z0-9_]{2,40}");

	private final BrokerFeeds feeds;

	InternalInstrumentsController(BrokerFeeds feeds) {
		this.feeds = feeds;
	}

	/**
	 * Instruments matching every word ({@code w}, in capitals; at most 4) in the symbol or the name,
	 * best first; expired contracts never show. {@code kind} (STOCK, ETF, INDEX, FUTURE, OPTION; repeatable)
	 * and {@code group} (a ready-made list, see {@link #groups()}) narrow it, and with one of them the words
	 * may be left out.
	 */
	@GetMapping("/search")
	public SearchResult search(@RequestParam long userId, @RequestParam(name = "w", required = false) List<String> words,
			@RequestParam(required = false) String exchange, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(name = "kind", required = false) Set<InstrumentKind> kinds,
			@RequestParam(required = false) String group, @RequestParam(required = false) String broker) {
		BrokerFeed feed = feeds.of(broker, userId);
		Set<InstrumentKind> only = kinds == null ? Set.of() : kinds;
		String from = group == null || group.isBlank() ? null : group.trim().toUpperCase(Locale.ROOT);
		if (from != null && !GROUP.matcher(from).matches()) {
			throw MarketDataException.invalid("A ready-made list is named by its code, e.g. NIFTY_50.");
		}
		List<String> clean = words == null ? List.of() : words.stream().map(w -> w.trim().toUpperCase(Locale.ROOT)).filter(w -> !w.isEmpty()).toList();
		boolean nothingAsked = clean.isEmpty() && only.isEmpty() && from == null;
		if (nothingAsked || clean.size() > MAX_WORDS || !clean.stream().allMatch(w -> WORD.matcher(w).matches())) {
			throw MarketDataException.invalid("Give 1 to " + MAX_WORDS + " words of letters, digits or &_.- .");
		}
		String on = exchange == null || exchange.isBlank() ? null : exchange.trim().toUpperCase(Locale.ROOT);
		if (on != null && !EXCHANGE.matcher(on).matches()) {
			throw MarketDataException.invalid("An exchange is 2-6 letters, e.g. NSE.");
		}
		ReferenceLists reference = feed.search().reference();
		List<Item> items = feed.search()
				.search(userId, new InstrumentSearch.Request(clean, on, only, from, Math.clamp(limit, 1, MAX_LIMIT)))
				.stream().map(i -> Item.of(i, feed.settlements(), reference)).toList();
		return new SearchResult(items, status(feed, feed.instruments().state()));
	}

	/** The ready-made lists there are now: index members from the exchange, and the stocks with futures and options. */
	@GetMapping("/groups")
	public List<GroupView> groups(@RequestParam(required = false) String broker) {
		return feeds.of(broker).search().groups().stream().map(g -> new GroupView(g.code(), g.name(), g.symbols().size())).toList();
	}

	/**
	 * One instrument by name, expired or not, with how it settles at expiry; with {@code userId}, an old list
	 * starts loading.
	 */
	@GetMapping("/find")
	public Found find(@RequestParam(name = "i") String instrument, @RequestParam(required = false) Long userId,
			@RequestParam(required = false) String broker) {
		BrokerFeed feed = userId == null ? feeds.of(broker) : feeds.of(broker, userId);
		InstrumentCatalog list = feed.instruments();
		ListStatus status = status(feed, userId == null ? list.state() : list.state(userId));
		return new Found(list.listed(Instrument.normalize(instrument))
				.map(i -> Item.of(i, feed.settlements(), feed.search().reference())).orElse(null), status);
	}

	/** Where the list stands; an old one starts loading with the user's login. */
	@GetMapping("/status")
	public ListStatus status(@RequestParam long userId, @RequestParam(required = false) String broker) {
		BrokerFeed feed = feeds.of(broker, userId);
		return status(feed, feed.instruments().state(userId));
	}

	/** "Load now": downloads the list again in the background, unless it is a few minutes old. */
	@PostMapping("/refresh")
	public ListStatus refresh(@RequestParam long userId, @RequestParam(required = false) String broker) {
		BrokerFeed feed = feeds.of(broker, userId);
		return status(feed, feed.instruments().refresh(userId));
	}

	private static ListStatus status(BrokerFeed feed, ListState state) {
		return ListStatus.of(feed.broker(), state);
	}
}
