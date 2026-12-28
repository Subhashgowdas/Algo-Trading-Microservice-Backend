package com.algotrade.marketdata.options;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Set;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Exchange;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.CandleHistory;

/**
 * How derivatives settle at expiry, and the verified prices they settle at.
 * <ul>
 *   <li><b>The rule</b> ({@link #rule}), given with the instrument so a plan saves it when it is made:
 *       an NSE or BSE index contract settles in cash on the index's close, a stock contract by
 *       delivering the shares at the stock's close; a currency contract in cash on the RBI reference
 *       rate; a commodity contract on its own terms (no rule given).</li>
 *   <li><b>The price</b> ({@link #close}): a cash-market instrument's close on a day that is over,
 *       from the broker's day candle for it: the exchange's official close, never a live tick.</li>
 * </ul>
 */
public class ExpirySettlements {

	/** How a contract settles. */
	public enum Type {
		/** Paid out in cash on the settlement price. */
		CASH,
		/** The underlying is delivered at the settlement price. */
		PHYSICAL
	}

	/**
	 * @param spot the cash-market instrument whose close it settles on (NSE:NIFTY 50, NSE:INFY); null when this
	 *             service gives no such price (currency contracts: the RBI reference rate)
	 */
	public record Rule(Type type, String spot) {}

	/**
	 * A cash-market instrument's close on a day.
	 *
	 * @param price    null when not {@code known}
	 * @param known    false while the day is not over, or when that day has no close
	 * @param verified the exchange's close from the broker's day candle of a finished day (always, when known)
	 * @param source   where the price comes from; null when not known
	 * @param note     why it is not known; null when it is
	 */
	public record Close(String instrument, LocalDate day, BigDecimal price, boolean known, boolean verified,
			String source, String note) {}

	private static final Set<String> CASH_MARKETS = Set.of(Exchange.NSE.name(), Exchange.BSE.name());

	private final Broker broker;
	private final CandleHistory history;
	private final MarketDataProperties.Options settings;
	private final Clock clock;

	public ExpirySettlements(Broker broker, CandleHistory history, MarketDataProperties.Options settings, Clock clock) {
		this.broker = broker;
		this.history = history;
		this.settings = settings;
		this.clock = clock;
	}

	/** How {@code instrument} settles at expiry; empty for one that does not expire, or a commodity contract. */
	public Optional<Rule> rule(Instrument instrument) {
		if (!instrument.hasOpenInterest()) {
			return Optional.empty(); // shares and indices never expire
		}
		Optional<Exchange> exchange = Exchange.find(instrument.exchange());
		if (exchange.isEmpty()) {
			return Optional.empty();
		}
		Optional<Exchange> cash = exchange.get().cash();
		if (cash.isPresent()) {
			String name = Instrument.normalize(instrument.name());
			String index = settings.spots().get(name);
			return Optional.of(index != null ? new Rule(Type.CASH, index)
					: new Rule(Type.PHYSICAL, cash.get().name() + ":" + name));
		}
		return switch (exchange.get()) {
			case CDS, BCD -> Optional.of(new Rule(Type.CASH, null));
			default -> Optional.empty(); // MCX: each contract's own terms
		};
	}

	/**
	 * {@code instrument}'s close on {@code day}, once that day is over: the broker's day candle for it.
	 *
	 * @throws MarketDataException INVALID for an instrument not on NSE or BSE, NOT_FOUND for one not listed, or
	 *                             whatever reading the candles throws
	 */
	public Close close(long userId, String instrument, LocalDate day) {
		String name = Instrument.normalize(instrument);
		int colon = name.indexOf(':');
		if (colon <= 0 || !CASH_MARKETS.contains(name.substring(0, colon))) {
			throw MarketDataException.invalid("A settlement price is the close of an NSE or BSE instrument, not " + name + ".");
		}
		if (day == null) {
			throw MarketDataException.invalid("day is required.");
		}
		ZoneId zone = clock.getZone();
		Instant now = clock.instant();
		if (!LocalDate.ofInstant(now, zone).isAfter(day)) {
			return new Close(name, day, null, false, false, null,
					"The close of " + name + " on " + day + " is taken once that day is over.");
		}
		var candles = history.candles(userId, name, Interval.DAY, day.atStartOfDay(), day.plusDays(1).atStartOfDay(), false);
		Optional<BigDecimal> price = candles.candles().stream()
				.filter(c -> LocalDate.ofInstant(Instant.ofEpochSecond(c.time()), zone).equals(day))
				.map(Candle::close).filter(p -> p != null && p.signum() > 0).findFirst();
		return price.map(p -> new Close(name, day, p, true, true, broker.name() + " day close of " + name + " on " + day, null))
				.orElseGet(() -> new Close(name, day, null, false, false, null, "No close for " + name + " on " + day
						+ " (not a trading day, or " + broker.name() + " has not published it yet)."));
	}
}
