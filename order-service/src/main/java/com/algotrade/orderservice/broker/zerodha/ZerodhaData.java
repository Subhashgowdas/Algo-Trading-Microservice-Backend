package com.algotrade.orderservice.broker.zerodha;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.MarginOrder;
import com.algotrade.orderservice.broker.BasketMargin;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerHolding;
import com.algotrade.orderservice.broker.BrokerPosition;
import com.algotrade.orderservice.broker.Product;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.DayQuote;
import com.algotrade.orderservice.broker.zerodha.KiteClient.Reply;
import com.algotrade.orderservice.discipline.Quote;

import tools.jackson.databind.JsonNode;

/**
 * Prices and funds from Kite, for the discipline engine.
 * <ul>
 *   <li>Price: {@code GET /quote/ltp?i=NSE:INFY}, the last traded price as of the call. Kept for
 *       {@link #QUOTE_FOR}, because Kite allows one quote request a second and the order ticket
 *       asks the engine as the trader types.</li>
 *   <li>Funds: {@code GET /user/margins/equity} (MCX: {@code commodity}), the segment's {@code net}:
 *       what is free after everything already used. Kept for {@link #FUNDS_FOR}.</li>
 *   <li>Day quotes: {@code GET /quote/ohlc?i=..&i=..}, last price and {@code ohlc.close} (the previous
 *       day's close), all instruments in one request. Kept for {@link #DAY_QUOTE_FOR}, and never asked
 *       more than once a second: the watchlist polls every 2 s. When Kite does not answer, what was
 *       read in the last {@link #DAY_QUOTE_STALE_FOR} is given instead.</li>
 * </ul>
 * With a {@link PriceFeed} (market-data-service, {@code app.market-data.url}), prices and day quotes are read
 * there first: its Kite ticker streams what is asked, so the watchlist and the engine no longer spend Kite's
 * one quote request a second. When the feed cannot answer, or has no price for an instrument, Kite is asked
 * as above; a missing login is a missing login either way.
 * <p>
 * No session, or one Kite refuses: NOT_LOGGED_IN. Anything else that is not a clear answer:
 * UNAVAILABLE. Never a made-up number.
 * <p>
 * Everything kept is kept per user: what one user's login read is never given to another user,
 * nor to anyone without a login of their own.
 */
public class ZerodhaData implements BrokerData {

	static final Duration QUOTE_FOR = Duration.ofSeconds(1);
	static final Duration FUNDS_FOR = Duration.ofSeconds(2);
	static final Duration DAY_QUOTE_FOR = Duration.ofSeconds(2);
	static final Duration DAY_QUOTE_STALE_FOR = Duration.ofSeconds(30);
	/** Positions and holdings are read at most this often per user (the screen polls them). */
	static final Duration PORTFOLIO_FOR = Duration.ofSeconds(3);
	static final Duration DAY_QUOTE_GAP = Duration.ofSeconds(1);
	/** Kite answers up to 1000 instruments per call; the watchlist asks far fewer. */
	static final int DAY_QUOTE_BATCH = 500;

	private record Kept<T>(T value, Instant until) {}

	private final KiteClient kite;
	private final KiteSessions sessions;
	private final Clock clock;
	/** Per user and instrument ({@link #key}). */
	private final Map<String, Kept<Optional<Quote>>> quotes = new ConcurrentHashMap<>();
	private final Map<String, Kept<BigDecimal>> funds = new ConcurrentHashMap<>();
	private final Map<Long, Kept<List<BrokerPosition>>> positions = new ConcurrentHashMap<>();
	private final Map<Long, Kept<List<BrokerHolding>>> holdings = new ConcurrentHashMap<>();
	/** Per user and instrument ({@link #key}); an empty value: Kite does not know it. */
	private final Map<String, Kept<Optional<DayQuote>>> dayQuotes = new ConcurrentHashMap<>();
	private final PriceFeed feed;
	private final java.util.concurrent.atomic.AtomicBoolean feedDown = new java.util.concurrent.atomic.AtomicBoolean();
	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ZerodhaData.class);
	private final Map<Long, Instant> lastDayQuoteCall = new ConcurrentHashMap<>();

	public ZerodhaData(ZerodhaProperties properties, KiteSessions sessions, Clock clock) {
		this(properties, sessions, clock, null);
	}

	/**
	 * @param feed where prices are read first (market-data-service's ticker); null: Kite's quote API only. When it
	 *             cannot answer, or has no price for an instrument, Kite is asked as before.
	 */
	public ZerodhaData(ZerodhaProperties properties, KiteSessions sessions, Clock clock, PriceFeed feed) {
		this.kite = new KiteClient(properties);
		this.sessions = sessions;
		this.clock = clock;
		this.feed = feed;
	}

	/** The feed's prices, or null when it is off or cannot answer now (then Kite is asked). */
	private Map<String, PriceFeed.FeedQuote> fromFeed(long userId, Collection<String> instruments, String mode) {
		if (feed == null) {
			return null;
		}
		try {
			return feed.quotes(userId, instruments, mode);
		} catch (BrokerDataException e) {
			if (e.reason() == Reason.NOT_LOGGED_IN) {
				throw e;
			}
			if (feedDown.compareAndSet(false, true)) {
				log.warn("Prices from market-data-service failed ({}); asking Kite directly until it answers", e.getMessage());
			}
			return null;
		}
	}

	@Override
	public String code() {
		return ZerodhaBroker.CODE;
	}

	@Override
	public Optional<Quote> quote(long userId, String instrument) {
		Instant now = clock.instant();
		Kept<Optional<Quote>> kept = quotes.get(key(userId, instrument));
		if (kept != null && now.isBefore(kept.until())) {
			return kept.value();
		}
		Map<String, PriceFeed.FeedQuote> fed = fromFeed(userId, List.of(instrument), "ltp");
		PriceFeed.FeedQuote f = fed == null ? null : fed.get(instrument);
		if (f != null) {
			feedDown.set(false);
			Optional<Quote> quote = Optional.of(new Quote(instrument, f.lastPrice(), f.at()));
			quotes.put(key(userId, instrument), new Kept<>(quote, now.plus(QUOTE_FOR)));
			return quote;
		}
		JsonNode data = call(userId, session -> kite.get(session, "/quote/ltp", "i", instrument), "price of " + instrument);
		JsonNode entry = data.path(instrument);
		Optional<Quote> quote = Optional.empty();
		if (entry.isObject()) {
			BigDecimal last = positive(entry.path("last_price"));
			if (last == null) {
				throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha gave no usable price for " + instrument + ".");
			}
			quote = Optional.of(new Quote(instrument, last, now));
		}
		quotes.put(key(userId, instrument), new Kept<>(quote, now.plus(QUOTE_FOR)));
		return quote;
	}

	@Override
	public BigDecimal availableFunds(long userId, String instrument) {
		String segment = instrument != null && instrument.startsWith("MCX:") ? "commodity" : "equity";
		String key = userId + "/" + segment;
		Instant now = clock.instant();
		Kept<BigDecimal> kept = funds.get(key);
		if (kept != null && now.isBefore(kept.until())) {
			return kept.value();
		}
		JsonNode data = call(userId, session -> kite.get(session, "/user/margins/" + segment), segment + " funds");
		JsonNode net = data.path("net");
		if (!net.isNumber()) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha gave no " + segment + " funds.");
		}
		BigDecimal value = new BigDecimal(net.asString());
		funds.put(key, new Kept<>(value, now.plus(FUNDS_FOR)));
		return value;
	}

	@Override
	public synchronized Map<String, DayQuote> dayQuotes(long userId, Collection<String> instruments) {
		Instant now = clock.instant();
		List<String> missing = instruments.stream().distinct().filter(i -> {
			Kept<Optional<DayQuote>> kept = dayQuotes.get(key(userId, i));
			return kept == null || !now.isBefore(kept.until());
		}).toList();
		boolean tooSoon = now.isBefore(lastDayQuoteCall.getOrDefault(userId, Instant.EPOCH).plus(DAY_QUOTE_GAP));
		if (!missing.isEmpty() && !(tooSoon && allKept(userId, missing, now))) {
			lastDayQuoteCall.put(userId, now);
			try {
				for (int from = 0; from < missing.size(); from += DAY_QUOTE_BATCH) {
					List<String> batch = missing.subList(from, Math.min(missing.size(), from + DAY_QUOTE_BATCH));
					Map<String, PriceFeed.FeedQuote> fed = fromFeed(userId, batch, "quote");
					if (fed != null) {
						feedDown.set(false);
						for (String instrument : batch) {
							PriceFeed.FeedQuote f = fed.get(instrument);
							dayQuotes.put(key(userId, instrument), new Kept<>(f == null ? Optional.empty()
									: Optional.of(new DayQuote(instrument, f.lastPrice(), f.previousClose(), f.at())),
									now.plus(DAY_QUOTE_FOR)));
						}
						continue;
					}
					JsonNode data = call(userId, session -> kite.get(session, "/quote/ohlc", "i", batch), "prices");
					for (String instrument : batch) {
						dayQuotes.put(key(userId, instrument), new Kept<>(dayQuote(instrument, data.path(instrument), now),
								now.plus(DAY_QUOTE_FOR)));
					}
				}
			} catch (BrokerDataException e) {
				if (e.reason() != Reason.UNAVAILABLE || !allKept(userId, missing, now)) {
					throw e;
				}
			}
		}
		Map<String, DayQuote> result = new LinkedHashMap<>();
		for (String instrument : instruments) {
			Kept<Optional<DayQuote>> kept = dayQuotes.get(key(userId, instrument));
			if (kept != null) {
				kept.value().ifPresent(q -> result.put(instrument, q));
			}
		}
		return result;
	}

	/** Every one of them read from Kite with this user's login in the last {@link #DAY_QUOTE_STALE_FOR}. */
	private boolean allKept(long userId, List<String> instruments, Instant now) {
		return instruments.stream().allMatch(i -> {
			Kept<Optional<DayQuote>> kept = dayQuotes.get(key(userId, i));
			return kept != null && now.isBefore(kept.until().minus(DAY_QUOTE_FOR).plus(DAY_QUOTE_STALE_FOR));
		});
	}

	private static String key(long userId, String instrument) {
		return userId + "|" + instrument;
	}

	private static Optional<DayQuote> dayQuote(String instrument, JsonNode entry, Instant now) {
		if (!entry.isObject()) {
			return Optional.empty();
		}
		BigDecimal last = positive(entry.path("last_price"));
		if (last == null) {
			return Optional.empty();
		}
		return Optional.of(new DayQuote(instrument, last, positive(entry.path("ohlc").path("close")), now));
	}

	/** {@code GET /portfolio/positions}: the net positions of the day (open, carried, or closed today). */
	@Override
	public List<BrokerPosition> positions(long userId) {
		Instant now = clock.instant();
		Kept<List<BrokerPosition>> kept = positions.get(userId);
		if (kept != null && now.isBefore(kept.until())) {
			return kept.value();
		}
		JsonNode net = call(userId, session -> kite.get(session, "/portfolio/positions"), "positions").path("net");
		List<BrokerPosition> found = new java.util.ArrayList<>();
		for (JsonNode p : net) {
			Product product = product(KiteClient.text(p.path("product")));
			String instrument = instrument(p);
			if (product == null || instrument == null) {
				continue; // a product AlgoTrade does not trade (cover, bracket)
			}
			found.add(new BrokerPosition(instrument, product, p.path("quantity").asInt(), decimal(p.path("average_price")),
					decimal(p.path("last_price")), decimal(p.path("pnl")), p.path("overnight_quantity").asInt() != 0,
					p.path("multiplier").isNumber() ? decimal(p.path("multiplier")) : BigDecimal.ONE));
		}
		List<BrokerPosition> value = List.copyOf(found);
		positions.put(userId, new Kept<>(value, now.plus(PORTFOLIO_FOR)));
		return value;
	}

	/**
	 * {@code POST /margins/basket?consider_positions=true&mode=compact}: the orders priced together,
	 * with the open positions counted (a new leg that hedges one needs less). {@code initial} is
	 * without the hedge benefit, {@code final} with it.
	 */
	@Override
	public Optional<BasketMargin> basketMargin(long userId, List<MarginOrder> orders) {
		if (orders.isEmpty()) {
			return Optional.of(new BasketMargin(BigDecimal.ZERO, BigDecimal.ZERO, List.of()));
		}
		List<Map<String, Object>> body = new java.util.ArrayList<>();
		for (MarginOrder o : orders) {
			int colon = o.instrument().indexOf(':');
			if (colon <= 0) {
				throw new BrokerDataException(Reason.UNAVAILABLE, "Not an instrument: " + o.instrument());
			}
			Map<String, Object> order = new java.util.LinkedHashMap<>();
			order.put("exchange", o.instrument().substring(0, colon));
			order.put("tradingsymbol", o.instrument().substring(colon + 1));
			order.put("transaction_type", o.side().name());
			order.put("variety", "regular");
			order.put("product", o.product().name());
			order.put("order_type", switch (o.type()) {
				case SL_M -> "SL-M";
				default -> o.type().name();
			});
			order.put("quantity", o.quantity());
			order.put("price", o.price() == null ? 0 : o.price());
			order.put("trigger_price", o.triggerPrice() == null ? 0 : o.triggerPrice());
			body.add(order);
		}
		JsonNode data = call(userId,
				session -> kite.postJson(session, "/margins/basket?consider_positions=true&mode=compact", body),
				"basket margin");
		BigDecimal separate = decimal(data.path("initial").path("total"));
		BigDecimal combined = decimal(data.path("final").path("total"));
		if (separate == null || combined == null) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha's basket margin could not be read.");
		}
		List<BigDecimal> each = new java.util.ArrayList<>();
		for (JsonNode o : data.path("orders")) {
			BigDecimal total = decimal(o.path("total"));
			each.add(total == null ? BigDecimal.ZERO : total);
		}
		return Optional.of(new BasketMargin(separate, combined, List.copyOf(each)));
	}

	/** {@code GET /portfolio/holdings}: shares in the demat account, and those bought awaiting delivery. */
	@Override
	public List<BrokerHolding> holdings(long userId) {
		Instant now = clock.instant();
		Kept<List<BrokerHolding>> kept = holdings.get(userId);
		if (kept != null && now.isBefore(kept.until())) {
			return kept.value();
		}
		JsonNode data = call(userId, session -> kite.get(session, "/portfolio/holdings"), "holdings");
		List<BrokerHolding> found = new java.util.ArrayList<>();
		for (JsonNode h : data) {
			String instrument = instrument(h);
			if (instrument == null) {
				continue;
			}
			found.add(new BrokerHolding(instrument, h.path("quantity").asInt(), h.path("t1_quantity").asInt(),
					decimal(h.path("average_price")), decimal(h.path("last_price")), decimal(h.path("pnl")),
					decimal(h.path("day_change_percentage"))));
		}
		List<BrokerHolding> value = List.copyOf(found);
		holdings.put(userId, new Kept<>(value, now.plus(PORTFOLIO_FOR)));
		return value;
	}

	private static String instrument(JsonNode node) {
		String exchange = KiteClient.text(node.path("exchange"));
		String symbol = KiteClient.text(node.path("tradingsymbol"));
		return exchange == null || symbol == null ? null : exchange + ":" + symbol;
	}

	static Product product(String kite) {
		if (kite == null) {
			return null;
		}
		try {
			return Product.valueOf(kite.trim().toUpperCase(java.util.Locale.ROOT));
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	private static BigDecimal decimal(JsonNode node) {
		return node.isNumber() ? new BigDecimal(node.asString()) : null;
	}

	private JsonNode call(long userId, java.util.function.Function<KiteSession, Reply> request, String what) {
		Optional<KiteSession> session;
		try {
			session = sessions.find(userId);
		} catch (RuntimeException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "The Zerodha session could not be read: " + e.getMessage());
		}
		if (session.isEmpty()) {
			throw new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first.");
		}
		Reply reply = request.apply(session.get());
		if (reply instanceof Reply.Ok ok) {
			return ok.data();
		}
		if (reply instanceof Reply.Failed failed) {
			if ("TokenException".equals(failed.errorType())) {
				sessions.forget(userId);
				throw new BrokerDataException(Reason.NOT_LOGGED_IN,
						"The Zerodha login has expired: log in to Zerodha again.");
			}
			throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha could not give the " + what + ": "
					+ (failed.httpStatus() == 429 ? "too many requests" : failed.message()) + ".");
		}
		throw new BrokerDataException(Reason.UNAVAILABLE, "Zerodha did not answer for the " + what + ".");
	}

	private static BigDecimal positive(JsonNode node) {
		if (!node.isNumber()) {
			return null;
		}
		BigDecimal value = new BigDecimal(node.asString());
		return value.signum() > 0 ? value : null;
	}
}
