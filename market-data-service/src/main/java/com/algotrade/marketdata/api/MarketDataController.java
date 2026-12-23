package com.algotrade.marketdata.api;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.MarketDataException;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.ticker.KiteTicker;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.security.AuthenticatedUser;

/**
 * Market data of the user's Zerodha account (paper trading uses the same feed), read with their own
 * Zerodha login. All of it needs {@code broker:read}. Instruments are EXCHANGE:SYMBOL, given as
 * {@code ?i=NSE:INFY&i=NFO:NIFTY26DEC24000CE} (or comma-separated).
 * <p>
 * {@code broker}, when given, must be ZERODHA or PAPER: this service has Zerodha's data only, and
 * never answers one broker's account with another's.
 */
@RestController
@RequestMapping("/api/market-data")
public class MarketDataController {

	/** Accounts this service may answer: Zerodha's, and paper (which trades on Zerodha's prices). */
	static final Set<String> BROKERS = Set.of(KiteAccess.BROKER, "PAPER");

	public record StatusView(String broker, boolean enabled, Boolean loggedIn, boolean streaming, int subscribed,
			long openStreams, Instant instrumentsLoadedAt, Integer instrumentCount, String note) {}


	private final KiteAccess kite;
	private final InstrumentIndex index;
	private final Quotes quotes;
	private final HistoricalService history;
	private final OptionChainService chains;
	private final StreamHub hub;
	private final KiteTicker ticker;
	private final QuoteReader reader;

	public MarketDataController(KiteAccess kite, InstrumentIndex index, Quotes quotes,
			HistoricalService history, OptionChainService chains, StreamHub hub, KiteTicker ticker, QuoteReader reader) {
		this.reader = reader;
		this.kite = kite;
		this.index = index;
		this.quotes = quotes;
		this.history = history;
		this.chains = chains;
		this.hub = hub;
		this.ticker = ticker;
	}

	/** Whether data is on, the user logged in to Zerodha, their ticker socket up, and the instrument list loaded. */
	@GetMapping("/status")
	public StatusView status(@AuthenticationPrincipal AuthenticatedUser user) {
		long userId = user.userId();
		var list = index.loaded();
		Boolean loggedIn = null;
		String note = null;
		if (!kite.enabled()) {
			note = "Zerodha market data is turned off in market-data-service (app.kite.enabled).";
		} else {
			try {
				loggedIn = kite.find(userId).isPresent();
			} catch (MarketDataException e) {
				note = e.getMessage();
			}
		}
		return new StatusView(KiteAccess.BROKER, kite.enabled(), loggedIn, ticker.isConnected(userId),
				ticker.subscribed(userId), hub.open(userId), list.map(s -> s.loadedAt()).orElse(null),
				list.map(s -> s.count()).orElse(null), note);
	}

	/** The latest state now (stream if live, else Kite's quote API); streamed for a while after. */
	@GetMapping("/quotes")
	public QuoteReader.QuoteList quotes(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i") List<String> instruments, @RequestParam(required = false) String mode,
			@RequestParam(required = false) String broker) {
		broker(broker);
		return reader.read(user.userId(), names(instruments, 200), mode(mode));
	}

	/**
	 * Candles: {@code interval} minute, 3minute, 5minute, 10minute, 15minute, 30minute, 60minute or
	 * day; {@code from} and {@code to} (IST) a date ({@code 2026-12-01}) or a date and time
	 * ({@code 2026-12-01T09:15}); {@code to} left out: up to now. A date as {@code to} includes that day.
	 */
	@GetMapping("/candles")
	public HistoricalService.Candles candles(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i") String instrument, @RequestParam String interval, @RequestParam String from,
			@RequestParam(required = false) String to, @RequestParam(defaultValue = "false") boolean continuous,
			@RequestParam(required = false) String broker) {
		broker(broker);
		return history.candles(user.userId(), InstrumentIndex.normalize(instrument), interval(interval),
				time(from, "from", false), to == null || to.isBlank() ? null : time(to, "to", true), continuous);
	}

	/** Underlyings with options on {@code exchange} (NFO by default; BFO, MCX, CDS, BCD). */
	@GetMapping("/option-chain/underlyings")
	public List<String> underlyings(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam(required = false) String broker) {
		broker(broker);
		return chains.underlyings(user.userId(), exchange);
	}

	/** Expiries from today on, nearest first. */
	@GetMapping("/option-chain/expiries")
	public List<LocalDate> expiries(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String broker) {
		broker(broker);
		return chains.expiries(user.userId(), exchange, underlying);
	}

	/** The chain now; {@code expiry} left out: the nearest; {@code strikes} each side of the money. */
	@GetMapping("/option-chain")
	public OptionChainService.Chain chain(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String expiry, @RequestParam(required = false) Integer strikes,
			@RequestParam(required = false) String broker) {
		broker(broker);
		return chains.chain(user.userId(), exchange, underlying, date(expiry), strikes);
	}

	/**
	 * Live ticks as server-sent events ({@code snapshot}, then {@code ticks} with what changed);
	 * {@code candles}, an intraday interval, adds the forming candle of each changed instrument.
	 */
	@GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter stream(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i") List<String> instruments, @RequestParam(required = false) String mode,
			@RequestParam(required = false) String candles, @RequestParam(required = false) String broker) {
		broker(broker);
		List<Instrument> found = new ArrayList<>();
		for (String n : names(instruments, Integer.MAX_VALUE)) {
			found.add(index.require(user.userId(), n));
		}
		return hub.ticks(user.userId(), found, mode(mode), candles == null || candles.isBlank() ? null : interval(candles));
	}

	/** The option chain as server-sent events ({@code chain}, again whenever it changed). */
	@GetMapping(path = "/option-chain/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter chainStream(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String expiry, @RequestParam(required = false) Integer strikes,
			@RequestParam(required = false) String broker) {
		broker(broker);
		return hub.chain(user.userId(), exchange, underlying, date(expiry), strikes);
	}

	// ---------------------------------------------------------------- parameters

	static void broker(String broker) {
		if (broker != null && !broker.isBlank() && !BROKERS.contains(broker.trim().toUpperCase(Locale.ROOT))) {
			throw MarketDataException.invalid("market-data-service has Zerodha's data only (broker ZERODHA or PAPER), not "
					+ broker.trim() + "'s.");
		}
	}

	static List<String> names(List<String> raw, int max) {
		Set<String> names = new LinkedHashSet<>();
		for (String r : raw == null ? List.<String>of() : raw) {
			for (String part : r.split(",")) {
				if (!part.isBlank()) {
					names.add(InstrumentIndex.normalize(part));
				}
			}
		}
		if (names.isEmpty()) {
			throw MarketDataException.invalid("Name at least one instrument, e.g. ?i=NSE:INFY.");
		}
		if (names.size() > max) {
			throw MarketDataException.invalid("At most " + max + " instruments at a time.");
		}
		return List.copyOf(names);
	}

	static Mode mode(String mode) {
		try {
			return Mode.parse(mode);
		} catch (IllegalArgumentException e) {
			throw MarketDataException.invalid(e.getMessage() + ".");
		}
	}

	private static Interval interval(String interval) {
		try {
			return Interval.parse(interval);
		} catch (IllegalArgumentException e) {
			throw MarketDataException.invalid(e.getMessage() + ".");
		}
	}

	/** A date (start of day; as {@code to}: the end of it) or a date and time. */
	static LocalDateTime time(String text, String name, boolean end) {
		String t = text.trim();
		try {
			if (t.length() == 10) {
				LocalDate d = LocalDate.parse(t);
				return end ? d.plusDays(1).atStartOfDay() : d.atStartOfDay();
			}
			return LocalDateTime.parse(t.replace(' ', 'T'));
		} catch (DateTimeParseException e) {
			throw MarketDataException.invalid(name + " is a date (2026-12-01) or a date and time (2026-12-01T09:15).");
		}
	}

	private static LocalDate date(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			return LocalDate.parse(text.trim());
		} catch (DateTimeParseException e) {
			throw MarketDataException.invalid("expiry is a date, e.g. 2026-12-29.");
		}
	}
}
