package com.algotrade.marketdata.api;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.marketdata.api.InstrumentViews.Found;
import com.algotrade.marketdata.api.InstrumentViews.Item;
import com.algotrade.marketdata.api.InstrumentViews.ListStatus;
import com.algotrade.marketdata.api.InstrumentViews.SearchResult;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentList;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.security.internal.InternalApiFilter;

/**
 * The broker's instrument list for other AlgoTrade services (order-service), behind the service key
 * ({@link InternalApiFilter}), never from a browser. None of it waits for a load: a missing or old list
 * starts loading in the background with the named user's own login, and the old one answers meanwhile.
 * {@code broker} must be one whose list this service has (ZERODHA; PAPER trades on it).
 */
@RestController
@RequestMapping("/internal/v1/instruments")
public class InternalInstrumentsController {

	static final int MAX_LIMIT = 50;
	static final int MAX_WORDS = 4;
	private static final Pattern WORD = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");
	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");

	private final InstrumentCatalog catalog;
	private final ExpirySettlements settlements;
	private final Clock clock;

	public InternalInstrumentsController(InstrumentCatalog catalog, ExpirySettlements settlements, Clock clock) {
		this.catalog = catalog;
		this.settlements = settlements;
		this.clock = clock;
	}

	/**
	 * Instruments matching every word ({@code w}, in capitals; at most 4) in the symbol or the name,
	 * best first; expired contracts never show.
	 */
	@GetMapping("/search")
	public SearchResult search(@RequestParam long userId, @RequestParam(name = "w") List<String> words,
			@RequestParam(required = false) String exchange, @RequestParam(defaultValue = "20") int limit,
			@RequestParam(required = false) String broker) {
		MarketDataController.broker(broker);
		List<String> clean = words.stream().map(w -> w.trim().toUpperCase(Locale.ROOT)).filter(w -> !w.isEmpty()).toList();
		if (clean.isEmpty() || clean.size() > MAX_WORDS || !clean.stream().allMatch(w -> WORD.matcher(w).matches())) {
			throw MarketDataException.invalid("Give 1 to " + MAX_WORDS + " words of letters, digits or &_.- .");
		}
		String on = exchange == null || exchange.isBlank() ? null : exchange.trim().toUpperCase(Locale.ROOT);
		if (on != null && !EXCHANGE.matcher(on).matches()) {
			throw MarketDataException.invalid("An exchange is 2-6 letters, e.g. NSE.");
		}
		InstrumentList.Query query = new InstrumentList.Query(clean, on, LocalDate.now(clock),
				Math.clamp(limit, 1, MAX_LIMIT));
		List<Item> items = catalog.search(userId, query).stream().map(i -> Item.of(i, settlements)).toList();
		return new SearchResult(items, ListStatus.of(catalog.state()));
	}

	/**
	 * One instrument by name, expired or not, with how it settles at expiry; with {@code userId}, an old list
	 * starts loading.
	 */
	@GetMapping("/find")
	public Found find(@RequestParam(name = "i") String instrument, @RequestParam(required = false) Long userId,
			@RequestParam(required = false) String broker) {
		MarketDataController.broker(broker);
		ListStatus list = ListStatus.of(userId == null ? catalog.state() : catalog.state(userId));
		return new Found(catalog.listed(Instrument.normalize(instrument)).map(i -> Item.of(i, settlements)).orElse(null),
				list);
	}

	/** Where the list stands; an old one starts loading with the user's login. */
	@GetMapping("/status")
	public ListStatus status(@RequestParam long userId, @RequestParam(required = false) String broker) {
		MarketDataController.broker(broker);
		return ListStatus.of(catalog.state(userId));
	}

	/** "Load now": downloads the list again in the background, unless it is a few minutes old. */
	@PostMapping("/refresh")
	public ListStatus refresh(@RequestParam long userId, @RequestParam(required = false) String broker) {
		MarketDataController.broker(broker);
		return ListStatus.of(catalog.refresh(userId));
	}
}
