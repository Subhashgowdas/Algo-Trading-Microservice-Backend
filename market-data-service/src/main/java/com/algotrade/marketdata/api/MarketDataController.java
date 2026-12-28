package com.algotrade.marketdata.api;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candles;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.feed.BrokerFeed;
import com.algotrade.marketdata.feed.BrokerFeeds;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.OptionHistory;
import com.algotrade.marketdata.options.OptionScan;
import com.algotrade.marketdata.options.Underlyings;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.stream.QuoteReader;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.security.AuthenticatedUser;

/**
 * Market data of the user's broker account, read with their own login to that broker. All of it needs {@code broker:read}. Instruments are EXCHANGE:SYMBOL, given as
 * {@code ?i=NSE:INFY&i=NFO:NIFTY26DEC24000CE} (or comma-separated).
 * <p>
 * {@code broker} is the account's (ZERODHA, FYERS): one broker's account is never answered with another's data.
 * PAPER, or none, is answered by the first broker the user is logged in to (see {@link BrokerFeeds}).
 */
@RestController
@RequestMapping("/api/market-data")
public class MarketDataController {

	public record StatusView(String broker, boolean enabled, Boolean loggedIn, boolean streaming, int subscribed,
			long openStreams, Instant instrumentsLoadedAt, Integer instrumentCount, String note) {}

	/** Order books of one page. */
	private static final int MAX_DEPTH = 5;

	private final BrokerFeeds feeds;

	MarketDataController(BrokerFeeds feeds) {
		this.feeds = feeds;
	}

	/** Whether the broker's data is on, the user logged in to it, their price socket up, and the instrument list loaded. */
	@GetMapping("/status")
	public StatusView status(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required = false) String broker) {
		long userId = user.userId();
		BrokerFeed feed = feeds.of(broker, userId);
		var list = feed.instruments().loaded();
		Boolean loggedIn = null;
		String note = null;
		if (!feed.access().enabled()) {
			note = feed.access().offNote();
		} else {
			try {
				loggedIn = feed.access().find(userId).isPresent();
			} catch (MarketDataException e) {
				note = e.getMessage();
			}
		}
		return new StatusView(feed.broker().code(), feed.access().enabled(), loggedIn, feed.ticker().isConnected(userId),
				feed.ticker().subscribed(userId), feed.streams().open(userId), list.map(s -> s.loadedAt()).orElse(null),
				list.map(s -> s.count()).orElse(null), note);
	}

	/** The latest state now (stream if live, else the broker's quote API); streamed for a while after. */
	@GetMapping("/quotes")
	public QuoteReader.QuoteList quotes(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i") List<String> instruments, @RequestParam(required = false) String mode,
			@RequestParam(required = false) String broker) {
		return feed(broker, user).quotes().read(user.userId(), names(instruments, 200), mode(mode), Use.READ);
	}

	/**
	 * Candles: {@code interval} minute, 3minute, 5minute, 10minute, 15minute, 30minute, 60minute or
	 * day; {@code from} and {@code to} (IST) a date ({@code 2026-12-01}) or a date and time
	 * ({@code 2026-12-01T09:15}); {@code to} left out: up to now. A date as {@code to} includes that day.
	 */
	@GetMapping("/candles")
	public Candles candles(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i") String instrument, @RequestParam String interval, @RequestParam String from,
			@RequestParam(required = false) String to, @RequestParam(defaultValue = "false") boolean continuous,
			@RequestParam(required = false) String broker) {
		return feed(broker, user).candles().candles(user.userId(), Instrument.normalize(instrument), interval(interval),
				time(from, "from", false), to == null || to.isBlank() ? null : time(to, "to", true), continuous);
	}

	/** Underlyings with options on {@code exchange} (NFO, BFO, MCX, CDS, BCD); left out: on all of them. */
	@GetMapping("/option-chain/underlyings")
	public List<Underlyings.Underlying> underlyings(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam(required = false) String broker) {
		return feed(broker, user).underlyings().list(user.userId(), exchange);
	}

	/** Expiries from today on, nearest first. */
	@GetMapping("/option-chain/expiries")
	public List<LocalDate> expiries(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String broker) {
		return feed(broker, user).chains().expiries(user.userId(), exchange, underlying);
	}

	/** The chain now; {@code expiry} left out: the nearest; {@code strikes} each side of the money. */
	@GetMapping("/option-chain")
	public OptionChainService.Chain chain(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String expiry, @RequestParam(required = false) Integer strikes,
			@RequestParam(required = false) String broker) {
		return feed(broker, user).chains().chain(user.userId(), exchange, underlying, date(expiry), strikes);
	}

	/**
	 * How the chain went through the last session: OI, put-call ratio, max pain, volatility and premium, every five
	 * minutes. Read in the background: {@code loading} with how far it is, asked again until it is done.
	 */
	@GetMapping("/option-chain/history")
	public OptionHistory.View chainHistory(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String expiry, @RequestParam(required = false) Integer strikes,
			@RequestParam(required = false) String broker) {
		BrokerFeed feed = feed(broker, user);
		return feed.chainHistory().of(user.userId(), feed.chains().window(user.userId(), exchange, underlying, date(expiry), strikes));
	}

	/** Every NSE underlying with futures and options side by side: volatility, implied move, open interest build-up. */
	@GetMapping("/option-scan")
	public OptionScan.View scan(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam(required = false) String broker) {
		return feed(broker, user).optionScan().view(user.userId());
	}

	/**
	 * Live ticks as server-sent events ({@code snapshot}, then {@code ticks} with what changed);
	 * {@code candles} adds the forming candle: an intraday interval for every instrument
	 * ({@code 5minute}), or one instrument's ({@code NSE:INFY@5minute}, which is then streamed too);
	 * several are given one after the other, so one stream feeds a page of charts. {@code depth} names the
	 * instruments whose order book is on the screen (they are streamed too): five levels a side, or more where
	 * the broker has them. An instrument the
	 * broker does not list (an expired contract on a watchlist) is left out; the snapshot has the rest.
	 */
	@GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter stream(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(name = "i") List<String> instruments, @RequestParam(required = false) String mode,
			@RequestParam(required = false) List<String> candles, @RequestParam(required = false) List<String> depth,
			@RequestParam(required = false) String broker) {
		BrokerFeed feed = feed(broker, user);
		Set<Interval> ofAll = EnumSet.noneOf(Interval.class);
		Map<String, Set<Interval>> ofOne = new LinkedHashMap<>();
		for (String wanted : candles == null ? List.<String>of() : candles) {
			int at = wanted.lastIndexOf('@');
			if (at > 0) {
				ofOne.computeIfAbsent(Instrument.normalize(wanted.substring(0, at)), n -> EnumSet.noneOf(Interval.class))
						.add(interval(wanted.substring(at + 1)));
			} else if (!wanted.isBlank()) {
				ofAll.add(interval(wanted));
			}
		}
		Set<String> names = new LinkedHashSet<>(names(instruments, Integer.MAX_VALUE));
		names.addAll(ofOne.keySet());
		List<String> books = depth == null || depth.isEmpty() ? List.of() : names(depth, MAX_DEPTH);
		names.addAll(books);
		Map<String, Instrument> listed = feed.instruments().ensure(user.userId()).byName();
		List<Instrument> found = new ArrayList<>();
		Map<Instrument, Set<Interval>> forming = new LinkedHashMap<>();
		for (String name : names) {
			Instrument instrument = listed.get(name);
			if (instrument == null) {
				continue;
			}
			found.add(instrument);
			Set<Interval> intervals = EnumSet.copyOf(ofAll);
			intervals.addAll(ofOne.getOrDefault(name, Set.of()));
			if (!intervals.isEmpty()) {
				forming.put(instrument, intervals);
			}
		}
		if (found.isEmpty()) {
			throw MarketDataException.notFound(feed.broker().name() + " lists none of these instruments.");
		}
		Set<Instrument> withDepth = books.stream().map(listed::get).filter(Objects::nonNull).collect(Collectors.toSet());
		return feed.streams().ticks(user.userId(), found, mode(mode), withDepth, forming);
	}

	/** The option chain as server-sent events ({@code chain}, again whenever it changed). */
	@GetMapping(path = "/option-chain/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter chainStream(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String exchange, @RequestParam String underlying,
			@RequestParam(required = false) String expiry, @RequestParam(required = false) Integer strikes,
			@RequestParam(required = false) String broker) {
		return feed(broker, user).streams().chain(user.userId(), exchange, underlying, date(expiry), strikes);
	}

	// ---------------------------------------------------------------- parameters

	private BrokerFeed feed(String broker, AuthenticatedUser user) {
		return feeds.of(broker, user.userId());
	}

	static List<String> names(List<String> raw, int max) {
		Set<String> names = new LinkedHashSet<>();
		for (String r : raw == null ? List.<String>of() : raw) {
			for (String part : r.split(",")) {
				if (!part.isBlank()) {
					names.add(Instrument.normalize(part));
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
