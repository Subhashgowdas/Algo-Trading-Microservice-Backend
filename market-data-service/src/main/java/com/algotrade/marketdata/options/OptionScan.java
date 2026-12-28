package com.algotrade.marketdata.options;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Exchange;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.OpenInterest;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/**
 * Every NSE stock and index with futures and options side by side, on its near-month contracts: price, at-the-money
 * volatility and where it stands in the days kept so far, the move the straddle prices in, and what the future's
 * open interest did. Two quote requests of the broker; the answer is kept for {@code scan-for} and is the same
 * for every user.
 */
public class OptionScan {

	private static final Logger log = LoggerFactory.getLogger(OptionScan.class);

	private static final Exchange EXCHANGE = Exchange.NFO;

	/** What price and open interest together say about new positions. */
	public enum BuildUp {
		LONG_BUILD_UP, SHORT_BUILD_UP, SHORT_COVERING, LONG_UNWINDING;

		static BuildUp of(int price, long oi) {
			if (price == 0 || oi == 0) {
				return null;
			}
			return price > 0 ? (oi > 0 ? LONG_BUILD_UP : SHORT_COVERING) : oi > 0 ? SHORT_BUILD_UP : LONG_UNWINDING;
		}
	}

	/**
	 * @param atmIv        in percent
	 * @param ivPercentile the share of the kept days with a lower volatility, in percent; null until {@code ivDays} are
	 *                     enough to say so
	 * @param impliedMove  the at-the-money straddle's premium as a share of the price, in percent
	 * @param oiChange     of the near-month future since the last close, in percent; null until the close is known
	 */
	public record Row(String exchange, String underlying, Underlyings.Kind kind, String spotInstrument, BigDecimal spot,
			BigDecimal change, BigDecimal changePercent, LocalDate expiry, Double atmIv, Integer ivPercentile, int ivDays,
			Double impliedMove, String future, Long futureOi, Double oiChange, BuildUp buildUp) {}

	public record View(Instant at, List<Row> rows) {}

	private record Subject(Underlyings.Underlying underlying, Instrument spot, Instrument future) {}

	private record Money(BigDecimal strike, Instrument call, Instrument put) {}

	private final InstrumentCatalog index;
	private final Underlyings underlyings;
	private final QuoteSnapshot quotes;
	private final OpenInterest openInterest;
	private final IvDays ivDays;
	private final MarketDataProperties.Options settings;
	private final Supplier<Collection<Long>> connected;
	private final Clock clock;
	private View kept;

	/** @param connected the users with a live stream, for the reading no one asks for */
	public OptionScan(InstrumentCatalog index, Underlyings underlyings, QuoteSnapshot quotes, OpenInterest openInterest,
			IvDays ivDays, MarketDataProperties.Options settings, Supplier<Collection<Long>> connected, Clock clock) {
		this.connected = connected;
		this.index = index;
		this.underlyings = underlyings;
		this.quotes = quotes;
		this.openInterest = openInterest;
		this.ivDays = ivDays;
		this.settings = settings;
		this.clock = clock;
	}

	/** The scan, read with the user's login unless a recent one is there; others asking meanwhile wait for the same. */
	public synchronized View view(long userId) {
		Instant now = clock.instant();
		if (kept == null || now.isAfter(kept.at().plus(settings.scanFor()))) {
			kept = new View(now, read(userId));
		}
		return kept;
	}

	/** Keeps the day's volatilities shortly before the close, with the login of someone who is connected then. */
	public void keepDay() {
		connected.get().stream().findAny().ifPresent(userId -> {
			try {
				view(userId);
			} catch (MarketDataException e) {
				log.warn("Volatilities of the day not kept: {}", e.getMessage());
			}
		});
	}

	private List<Row> read(long userId) {
		List<Subject> subjects = underlyings.list(userId, EXCHANGE.name()).stream().map(u -> subject(userId, u))
				.filter(Objects::nonNull).toList();
		Map<Long, Tick> prices = quotes.read(userId,
				subjects.stream().flatMap(s -> List.of(s.spot(), s.future()).stream()).toList(), Mode.QUOTE, Use.ONCE);
		Map<Subject, Money> money = new HashMap<>();
		List<Instrument> legs = new ArrayList<>();
		for (Subject s : subjects) {
			BigDecimal spot = OptionChainService.price(prices.get(s.spot().token()));
			Money m = spot == null ? null : atTheMoney(userId, s, spot);
			if (m != null) {
				money.put(s, m);
				legs.add(m.call());
				legs.add(m.put());
			}
		}
		Map<Long, Tick> premiums = legs.isEmpty() ? Map.of() : quotes.read(userId, legs, Mode.FULL, Use.ONCE);
		Map<String, Long> before = openInterest.of(userId, subjects.stream().map(s -> s.future().instrument()).toList());
		Map<String, Double> volatilities = new HashMap<>();
		LocalDate today = LocalDate.ofInstant(clock.instant(), clock.getZone());
		subjects.forEach(s -> {
			Double iv = money.containsKey(s) && tradedOn(today, prices.get(s.spot().token()))
					? volatility(s, money.get(s), premiums) : null;
			if (iv != null) {
				volatilities.put(s.underlying().name(), iv);
			}
		});
		ivDays.save(today, volatilities);
		Map<String, Collection<Double>> past = ivDays.before(today);
		return subjects.stream().filter(s -> prices.containsKey(s.spot().token()))
				.map(s -> row(s, prices, money.get(s), premiums, before.get(s.future().instrument()),
						past.getOrDefault(s.underlying().name(), List.of())))
				.toList();
	}

	/** An underlying with its near-month future; null when it has none, or its spot is not listed. */
	private Subject subject(long userId, Underlyings.Underlying u) {
		Instrument spot = u.spot() == null ? null : index.listed(u.spot()).orElse(null);
		Instrument future = index.nearestFuture(userId, u.exchange(), u.name(), LocalDate.ofInstant(clock.instant(), clock.getZone()))
				.orElse(null);
		return spot == null || future == null ? null : new Subject(u, spot, future);
	}

	private Money atTheMoney(long userId, Subject s, BigDecimal spot) {
		LocalDate expiry = s.future().expiry();
		if (!index.expiries(userId, s.underlying().exchange(), s.underlying().name()).contains(expiry)) {
			return null;
		}
		List<Instrument> chain = index.options(userId, s.underlying().exchange(), s.underlying().name(), expiry);
		List<BigDecimal> strikes = Instrument.strikes(chain);
		BigDecimal strike = strikes.get(OptionChainService.nearest(strikes, spot));
		List<Instrument> pair = chain.stream().filter(i -> i.strike().compareTo(strike) == 0).toList();
		Instrument call = pair.stream().filter(Instrument::isCall).findFirst().orElse(null);
		Instrument put = pair.stream().filter(i -> !i.isCall()).findFirst().orElse(null);
		return call == null || put == null ? null : new Money(strike, call, put);
	}

	private boolean tradedOn(LocalDate day, Tick tick) {
		return tick != null && tick.at() != null && LocalDate.ofInstant(tick.at(), clock.getZone()).equals(day);
	}

	/** In percent, at the strike nearest the price; the forward comes from the call and the put themselves. */
	private Double volatility(Subject s, Money money, Map<Long, Tick> premiums) {
		Double call = OptionChainService.ivPrice(premiums.get(money.call().token()));
		Double put = OptionChainService.ivPrice(premiums.get(money.put().token()));
		if (call == null || put == null) {
			return null;
		}
		double years = Black76.years(clock.instant(),
				settings.expiresAt(EXCHANGE.name(), s.underlying().name(), s.future().expiry(), clock.getZone()));
		Double iv = Black76.impliedVol(call, put, money.strike().doubleValue(), years, settings.riskFreeRate());
		return iv == null ? null : OptionChainService.round(iv * 100, 2);
	}

	private Row row(Subject s, Map<Long, Tick> prices, Money money, Map<Long, Tick> premiums, Long oiBefore,
			Collection<Double> pastIv) {
		Tick tick = prices.get(s.spot().token());
		BigDecimal spot = OptionChainService.price(tick);
		BigDecimal change = spot == null || tick.close() == null || tick.close().signum() <= 0 ? null : spot.subtract(tick.close());
		BigDecimal percent = change == null ? null
				: change.multiply(BigDecimal.valueOf(100)).divide(tick.close(), 2, RoundingMode.HALF_UP);
		Double iv = money == null ? null : volatility(s, money, premiums);
		Double move = null;
		if (money != null) {
			Double call = OptionChainService.ivPrice(premiums.get(money.call().token()));
			Double put = OptionChainService.ivPrice(premiums.get(money.put().token()));
			move = call == null || put == null ? null : OptionChainService.round((call + put) / spot.doubleValue() * 100, 2);
		}
		Tick future = prices.get(s.future().token());
		Long oi = future == null ? null : future.oi();
		Double oiChange = oi == null || oiBefore == null || oiBefore == 0 ? null
				: OptionChainService.round((oi - oiBefore) * 100.0 / oiBefore, 2);
		BuildUp buildUp = oiChange == null || change == null ? null : BuildUp.of(change.signum(), oi - oiBefore);
		return new Row(s.underlying().exchange(), s.underlying().name(), s.underlying().kind(), s.spot().instrument(), spot,
				change, percent, s.future().expiry(), iv, IvDays.percentile(iv, pastIv), pastIv.size(), move,
				s.future().instrument(), oi, oiChange, buildUp);
	}
}
