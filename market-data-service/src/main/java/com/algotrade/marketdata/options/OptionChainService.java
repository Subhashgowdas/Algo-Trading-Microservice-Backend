package com.algotrade.marketdata.options;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Exchange;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.OpenInterest;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;

/**
 * The option chain of one underlying and expiry: for each strike around the money, the call and
 * the put with price, change, best bid and ask, volume, open interest, implied volatility and
 * Greeks; and for the chain, the spot, the forward the options are priced on, the at-the-money
 * strike, put-call ratio and max pain (both over the strikes shown).
 * <p>
 * The forward is the underlying future's price for commodity and currency options; for index and
 * stock options it comes from put-call parity at the money ({@code K + (C − P)·e^(rT)}), which
 * carries the market's own view of carry and dividends, else {@code spot·e^(rT)}. A leg's IV is
 * solved from the mid of its best bid and ask when both are there, else from its last price.
 * <p>
 * Every leg names its instrument (EXCHANGE:SYMBOL) with the chain's lot and tick size, so an order
 * is placed from the chain through order-service like any other.
 */
public class OptionChainService {

	/** A parity forward this far from the spot is bad data, not carry. */
	private static final double MAX_FORWARD_GAP = 0.05;

	/**
	 * One side of a strike. {@code iv} in percent; Greeks per one unit (see {@link Black76}). {@code previousOi}:
	 * the open interest at the last close, {@code oiChange} today's OI minus it (null until it is read).
	 */
	public record Leg(String instrument, BigDecimal lastPrice, BigDecimal change, BigDecimal changePercent,
			BigDecimal bid, Long bidQuantity, BigDecimal ask, Long askQuantity, Long volume, Long oi, Long oiDayHigh,
			Long oiDayLow, Long previousOi, Long oiChange, Double iv, Double delta, Double gamma, Double theta, Double vega, Double rho, Instant at) {}

	public record Row(BigDecimal strike, boolean atm, Leg call, Leg put) {}

	/**
	 * A chain.
	 *
	 * @param daysToExpiry calendar days to the expiry-day close, with fractions
	 * @param contractSize what a price is multiplied by for one of the quantity (CRUDEOIL: 100 barrels); null when the
	 *                     broker's list does not say
	 * @param pcr          put open interest / call open interest, over the strikes shown
	 * @param maxPain      the strike where option writers pay least at expiry, over the strikes shown
	 * @param callOiChange today's change of the calls' OI over the strikes shown (null until every one is known)
	 */
	public record Chain(String broker, String exchange, String underlying, LocalDate expiry, String spotInstrument,
			BigDecimal spot, BigDecimal forward, BigDecimal atmStrike, Double daysToExpiry, int lotSize, BigDecimal contractSize,
			BigDecimal tickSize, double riskFreeRate, Long callOi, Long putOi, Long callOiChange, Long putOiChange,
			Double pcr, BigDecimal maxPain,
			List<Row> rows, List<String> notes, Instant at) {}

	/** The instruments a chain shows: the spot (or future) and the legs of the strikes around the money. */
	public record Window(String exchange, String underlying, LocalDate expiry, Instrument spot, List<Instrument> legs,
			BigDecimal atm, int strikes) {

		public List<Instrument> all() {
			List<Instrument> all = new ArrayList<>(legs.size() + 1);
			all.add(spot);
			all.addAll(legs);
			return all;
		}
	}

	private final Broker broker;
	private final InstrumentCatalog index;
	private final QuoteSnapshot quotes;
	private final MarketDataProperties.Options settings;
	private final Mode legMode;
	private final Clock clock;
	private final OpenInterest openInterest;

	/**
	 * @param legMode      the lightest mode of the broker with the best bid and ask in it
	 * @param openInterest the last close's OI of each leg, for the day's change
	 */
	public OptionChainService(Broker broker, InstrumentCatalog index, QuoteSnapshot quotes, MarketDataProperties.Options settings,
			Mode legMode, Clock clock, OpenInterest openInterest) {
		this.broker = broker;
		this.index = index;
		this.quotes = quotes;
		this.settings = settings;
		this.clock = clock;
		this.legMode = legMode;
		this.openInterest = openInterest;
	}

	/** How each leg is streamed. */
	public Mode legMode() {
		return legMode;
	}

	public List<LocalDate> expiries(long userId, String exchange, String underlying) {
		return index.expiries(userId, exchange(exchange), name(underlying));
	}

	/** A chain read now, with the window it shows (a stream keeps the window and rebuilds the chain). */
	public record Read(Window window, Chain chain) {}

	/** The chain now, read with the user's login (the stream if live, else the broker's quote API). */
	public Chain chain(long userId, String exchange, String underlying, LocalDate expiry, Integer strikes) {
		return read(userId, exchange, underlying, expiry, strikes).chain();
	}

	public Read read(long userId, String exchange, String underlying, LocalDate expiry, Integer strikes) {
		String ex = exchange(exchange);
		String name = name(underlying);
		LocalDate exp = expiry != null ? expiry : nearestExpiry(userId, ex, name);
		int n = strikes(strikes);
		Instrument spot = spotOf(userId, ex, name, exp);
		Map<Long, Tick> spotTick = quotes.read(userId, List.of(spot), Mode.QUOTE);
		BigDecimal spotPrice = price(spotTick.get(spot.token()));
		Window window = window(userId, ex, name, exp, n, spotPrice);
		Map<Long, Tick> ticks = new HashMap<>(quotes.read(userId, window.legs(), legMode));
		ticks.putAll(spotTick);
		return new Read(window, build(userId, window, ticks));
	}

	/** The instruments a chain shows now, without its prices. */
	public Window window(long userId, String exchange, String underlying, LocalDate expiry, Integer strikes) {
		String ex = exchange(exchange);
		String name = name(underlying);
		LocalDate exp = expiry != null ? expiry : nearestExpiry(userId, ex, name);
		Instrument spot = spotOf(userId, ex, name, exp);
		return window(userId, ex, name, exp, strikes(strikes),
				price(quotes.read(userId, List.of(spot), Mode.QUOTE).get(spot.token())));
	}

	/** The instruments to show around {@code reference} (the spot), n strikes each side. */
	public Window window(long userId, String exchange, String underlying, LocalDate expiry, int strikes,
			BigDecimal reference) {
		String ex = exchange(exchange);
		String name = name(underlying);
		List<Instrument> chain = index.options(userId, ex, name, expiry);
		Instrument spot = spotOf(userId, ex, name, expiry);
		List<BigDecimal> all = Instrument.strikes(chain);
		int at = reference == null ? all.size() / 2 : nearest(all, reference);
		int n = Math.min(strikes(strikes), all.size());
		int from = Math.max(0, at - n);
		int to = Math.min(all.size(), at + n + 1);
		Set<BigDecimal> shown = Set.copyOf(all.subList(from, to));
		List<Instrument> legs = chain.stream().filter(i -> shown.contains(i.strike())).toList();
		return new Window(ex, name, expiry, spot, legs, all.get(at), n);
	}

	/** The chain from ticks already read, with the OI change known for {@code userId}'s legs (read in the background). */
	public Chain build(long userId, Window w, Map<Long, Tick> ticks) {
		Map<Long, Long> oi = w.legs().stream().anyMatch(i -> ticks.containsKey(i.token()) && ticks.get(i.token()).oi() == null)
				? openInterest.now(userId, w) : Map.of();
		return build(w, ticks, openInterest.of(userId, w.legs().stream().map(Instrument::instrument).toList()), oi);
	}

	/** The chain from ticks already read, without the OI change. */
	public Chain build(Window w, Map<Long, Tick> ticks) {
		return build(w, ticks, Map.of(), Map.of());
	}

	/**
	 * The chain from ticks already read (a stream builds it from the book every push).
	 *
	 * @param previous the last close's OI, by instrument
	 * @param oiNow    the OI of contracts whose ticks have none, by token
	 */
	private Chain build(Window w, Map<Long, Tick> ticks, Map<String, Long> previous, Map<Long, Long> oiNow) {
		Instant now = clock.instant();
		List<String> notes = new ArrayList<>();
		double r = settings.riskFreeRate();
		Instant expiresAt = settings.expiresAt(w.exchange(), w.underlying(), w.expiry(), clock.getZone());
		double seconds = Duration.between(now, expiresAt).toSeconds();
		double t = Black76.years(now, expiresAt);
		boolean priced = seconds >= 60;
		if (!priced) {
			notes.add("The expiry is over or under a minute away: no IV or Greeks.");
		}
		BigDecimal spot = price(ticks.get(w.spot().token()));
		if (spot == null) {
			notes.add("No price for " + w.spot().instrument() + " yet: no forward, IV or Greeks.");
		}

		Map<BigDecimal, Instrument[]> byStrike = new java.util.TreeMap<>();
		for (Instrument i : w.legs()) {
			byStrike.computeIfAbsent(i.strike(), k -> new Instrument[2])[i.isCall() ? 0 : 1] = i;
		}
		List<BigDecimal> strikes = List.copyOf(byStrike.keySet());
		BigDecimal atm = spot == null || strikes.isEmpty() ? w.atm() : strikes.get(nearest(strikes, spot));

		Double forward = null;
		if (spot != null) {
			forward = forward(w, byStrike.get(atm), ticks, spot.doubleValue(), atm.doubleValue(), r, t, notes);
		}

		List<Row> rows = new ArrayList<>();
		long callOi = 0;
		long putOi = 0;
		boolean anyOi = false;
		Long callChange = 0L;
		Long putChange = 0L;
		for (Map.Entry<BigDecimal, Instrument[]> e : byStrike.entrySet()) {
			double k = e.getKey().doubleValue();
			Instrument[] pair = e.getValue();
			Leg call = leg(pair[0], ticks, previous, oiNow, true, forward, k, t, r, priced);
			Leg put = leg(pair[1], ticks, previous, oiNow, false, forward, k, t, r, priced);
			callChange = call == null ? callChange : add(callChange, call.oiChange());
			putChange = put == null ? putChange : add(putChange, put.oiChange());
			if (call != null && call.oi() != null) {
				callOi += call.oi();
				anyOi = true;
			}
			if (put != null && put.oi() != null) {
				putOi += put.oi();
				anyOi = true;
			}
			rows.add(new Row(e.getKey(), e.getKey().compareTo(atm) == 0, call, put));
		}
		Double pcr = anyOi && callOi > 0 ? round((double) putOi / callOi, 2) : null;
		BigDecimal maxPain = anyOi ? maxPain(rows) : null;
		Instrument any = w.legs().isEmpty() ? null : w.legs().getFirst();
		return new Chain(broker.code(), w.exchange(), w.underlying(), w.expiry(), w.spot().instrument(), spot,
				forward == null ? null : Numbers.plain(BigDecimal.valueOf(forward).setScale(2, RoundingMode.HALF_UP)), atm,
				round(seconds / 86400.0, 3), any == null ? 0 : any.lotSize(), any == null ? null : any.contractSize(), any == null ? null : any.tickSize(), r,
				anyOi ? callOi : null, anyOi ? putOi : null, anyOi ? callChange : null, anyOi ? putChange : null, pcr,
				maxPain, rows, notes, now);
	}

	// ---------------------------------------------------------------- pieces

	private Double forward(Window w, Instrument[] atmPair, Map<Long, Tick> ticks, double spot, double k, double r,
			double t, List<String> notes) {
		if (w.spot().isFuture()) {
			return spot; // options on a future are priced on it
		}
		double carry = spot * Math.exp(r * Math.max(t, 0));
		if (atmPair == null || atmPair[0] == null || atmPair[1] == null) {
			return carry;
		}
		Double c = ivPrice(ticks.get(atmPair[0].token()));
		Double p = ivPrice(ticks.get(atmPair[1].token()));
		if (c == null || p == null) {
			notes.add("No at-the-money call and put prices: forward is spot plus interest.");
			return carry;
		}
		double parity = k + (c - p) * Math.exp(r * Math.max(t, 0));
		if (!(parity > 0) || Math.abs(parity / spot - 1) > MAX_FORWARD_GAP) {
			notes.add("At-the-money prices do not fit the spot: forward is spot plus interest.");
			return carry;
		}
		return parity;
	}

	/** A sum that stays null once any part is unknown. */
	private static Long add(Long sum, Long part) {
		return sum == null || part == null ? null : sum + part;
	}

	private Leg leg(Instrument i, Map<Long, Tick> ticks, Map<String, Long> previous, Map<Long, Long> oiNow, boolean call,
			Double forward, double k, double t, double r, boolean priced) {
		if (i == null) {
			return null;
		}
		Tick tick = ticks.get(i.token());
		if (tick == null) {
			return new Leg(i.instrument(), null, null, null, null, null, null, null, null, null, null, null,
					previous.get(i.instrument()), null, null, null, null, null, null, null, null);
		}
		BigDecimal last = tick.lastPrice();
		BigDecimal change = last != null && tick.close() != null && tick.close().signum() > 0 ? last.subtract(tick.close()) : null;
		BigDecimal changePct = change == null ? null
				: Numbers.plain(change.multiply(BigDecimal.valueOf(100)).divide(tick.close(), MathContext.DECIMAL64)
						.setScale(2, RoundingMode.HALF_UP));
		Tick.Depth bid = tick.bestBid();
		Tick.Depth ask = tick.bestAsk();
		Double iv = null;
		Black76.Greeks g = null;
		Double px = ivPrice(tick);
		if (priced && forward != null && px != null) {
			iv = Black76.impliedVol(call, px, forward, k, t, r);
			if (iv != null) {
				g = Black76.greeks(call, forward, k, t, r, iv);
			}
		}
		Long oi = tick.oi() != null ? tick.oi() : oiNow.get(i.token());
		Long before = previous.get(i.instrument());
		return new Leg(i.instrument(), last, change == null ? null : Numbers.plain(change), changePct,
				price(bid), quantity(bid),
				price(ask), quantity(ask),
				tick.volume(), oi, tick.oiDayHigh(), tick.oiDayLow(), before, oi == null || before == null ? null : oi - before,
				iv == null ? null : round(iv * 100, 2),
				g == null ? null : round(g.delta(), 4), g == null ? null : round(g.gamma(), 6),
				g == null ? null : round(g.theta(), 2), g == null ? null : round(g.vega(), 2),
				g == null ? null : round(g.rho(), 2), tick.at());
	}

	private static BigDecimal price(Tick.Depth best) {
		return best == null || best.price().signum() <= 0 ? null : best.price();
	}

	/** Null when there is no such order, or the broker gave only its price. */
	private static Long quantity(Tick.Depth best) {
		return price(best) == null || best.quantity() <= 0 ? null : best.quantity();
	}

	/** The price IV is solved from: the mid of the best bid and ask when both are there, else the last price. */
	static Double ivPrice(Tick tick) {
		if (tick == null) {
			return null;
		}
		Tick.Depth bid = tick.bestBid();
		Tick.Depth ask = tick.bestAsk();
		if (bid != null && ask != null && bid.price().signum() > 0 && ask.price().compareTo(bid.price()) >= 0) {
			return (bid.price().doubleValue() + ask.price().doubleValue()) / 2;
		}
		return tick.lastPrice() != null && tick.lastPrice().signum() > 0 ? tick.lastPrice().doubleValue() : null;
	}

	static BigDecimal maxPain(List<Row> rows) {
		Map<BigDecimal, long[]> oi = new HashMap<>();
		rows.forEach(r -> oi.put(r.strike(), new long[] { oi(r.call()), oi(r.put()) }));
		return MaxPain.of(oi);
	}

	private static long oi(Leg leg) {
		return leg == null || leg.oi() == null ? 0 : leg.oi();
	}

	private Instrument spotOf(long userId, String exchange, String underlying, LocalDate expiry) {
		String mapped = settings.spots().get(underlying);
		if (mapped != null) {
			return index.require(userId, mapped);
		}
		Optional<Exchange> cash = Exchange.find(exchange).flatMap(Exchange::cash);
		if (cash.isPresent()) {
			return index.require(userId, cash.get().name() + ":" + underlying);
		}
		return index.nearestFuture(userId, exchange, underlying, expiry)
				.orElseThrow(() -> MarketDataException.notFound("No " + exchange + " " + underlying
						+ " future on or after " + expiry + " to price its options on."));
	}

	private LocalDate nearestExpiry(long userId, String exchange, String underlying) {
		List<LocalDate> all = index.expiries(userId, exchange, underlying);
		if (all.isEmpty()) {
			throw MarketDataException.notFound("No " + exchange + " " + underlying + " options expire from today on.");
		}
		return all.getFirst();
	}

	private int strikes(Integer asked) {
		int n = asked == null ? settings.strikes() : asked;
		if (n < 1 || n > settings.maxStrikes()) {
			throw MarketDataException.invalid("strikes is 1 to " + settings.maxStrikes() + " (each side of the money).");
		}
		return n;
	}

	static String exchange(String exchange) {
		if (exchange == null || exchange.isBlank()) {
			return Exchange.NFO.name();
		}
		return Exchange.find(exchange).filter(Exchange::hasOptions).map(Exchange::name)
				.orElseThrow(() -> MarketDataException.invalid("Options are on NFO, BFO, MCX, CDS or BCD (not " + exchange + ")."));
	}

	private static String name(String underlying) {
		if (underlying == null || underlying.isBlank()) {
			throw MarketDataException.invalid("underlying is required, e.g. NIFTY.");
		}
		return underlying.trim().toUpperCase(Locale.ROOT);
	}

	/**
	 * The index of the strike nearest {@code value} in an ascending list, by binary search: the insertion
	 * point and the strike below it are the only candidates. Halfway between two, the lower wins.
	 */
	static int nearest(List<BigDecimal> sorted, BigDecimal value) {
		int found = Collections.binarySearch(sorted, value);
		if (found >= 0) {
			return found;
		}
		int above = -found - 1;
		if (above == 0) {
			return 0;
		}
		if (above == sorted.size()) {
			return sorted.size() - 1;
		}
		BigDecimal below = value.subtract(sorted.get(above - 1));
		BigDecimal over = sorted.get(above).subtract(value);
		return below.compareTo(over) <= 0 ? above - 1 : above;
	}

	static BigDecimal price(Tick tick) {
		return tick == null || tick.lastPrice() == null || tick.lastPrice().signum() <= 0 ? null : tick.lastPrice();
	}

	static Double round(double value, int places) {
		if (Double.isNaN(value) || Double.isInfinite(value)) {
			return null;
		}
		return BigDecimal.valueOf(value).setScale(places, RoundingMode.HALF_UP).doubleValue();
	}
}
