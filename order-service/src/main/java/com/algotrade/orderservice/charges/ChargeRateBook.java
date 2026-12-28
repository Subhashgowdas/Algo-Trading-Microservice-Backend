package com.algotrade.orderservice.charges;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.algotrade.orderservice.cache.EffectiveIndex;
import com.algotrade.orderservice.cache.Snapshot;
import com.algotrade.orderservice.charges.ChargeRate.Side;
import com.algotrade.orderservice.trading.OrderSide;

/**
 * Every charge rate, in memory: what a fill or an estimate is charged is found without a database query.
 * Rates change a few times a year, by an admin through {@link ChargeRatesService} ({@link #changed}), or
 * by hand in the database (seen within {@link #MAX_AGE}).
 */
@Component
public class ChargeRateBook {

	static final Duration MAX_AGE = Duration.ofMinutes(5);

	/** One rate and the rates that replace it: the same charge of the same segment, exchange and side. */
	record Key(String brokerCode, Segment segment, String exchange, ChargeRate.Component component, Side side) {

		static Key of(ChargeRate r) {
			return new Key(r.getBrokerCode(), r.getSegment(), r.getExchange(), r.getComponent(), r.getSide());
		}
	}

	/** Of two rates with the same start, the one added last. */
	private static final Comparator<ChargeRate> LATER = Comparator.comparing(ChargeRate::getId,
			Comparator.nullsFirst(Comparator.naturalOrder()));

	private final Snapshot<EffectiveIndex<Key, ChargeRate>> book;

	public ChargeRateBook(ChargeRateRepository rates, Clock clock) {
		this.book = new Snapshot<>(
				() -> EffectiveIndex.of(rates.findAll(), Key::of, ChargeRate::getEffectiveFrom, LATER), MAX_AGE, clock);
	}

	/**
	 * The rate of each charge for one leg at {@code at}: for every charge, the rate in force for this exchange
	 * or every exchange ({@code *}), for this side or both, the most specific winning
	 * ({@link ChargesCalculator#pick}).
	 */
	public Map<ChargeRate.Component, ChargeRate> inForce(String brokerCode, Segment segment, Instant at, OrderSide side,
			String exchange) {
		EffectiveIndex<Key, ChargeRate> index = book.get();
		Side own = Side.valueOf(side.name());
		List<ChargeRate> found = new ArrayList<>();
		for (ChargeRate.Component component : ChargeRate.Component.values()) {
			for (String ex : exchange == null || ChargeRate.ANY_EXCHANGE.equals(exchange)
					? List.of(ChargeRate.ANY_EXCHANGE) : List.of(exchange, ChargeRate.ANY_EXCHANGE)) {
				for (Side s : List.of(own, Side.BOTH)) {
					index.at(new Key(brokerCode, segment, ex, component, s), at).ifPresent(found::add);
				}
			}
		}
		return ChargesCalculator.pick(found, side, exchange);
	}

	/**
	 * The rates of delivery shares bought and sold on one day: intraday's, as on a contract note, with the
	 * brokerage of the product they were traded in (MTF has its own; CNC shares pay the intraday one).
	 */
	public Map<ChargeRate.Component, ChargeRate> sameDay(String brokerCode, Segment segment, Instant at, OrderSide side,
			String exchange) {
		Map<ChargeRate.Component, ChargeRate> intraday = inForce(brokerCode, Segment.EQ_INTRADAY, at, side, exchange);
		if (segment != Segment.EQ_MTF || intraday.isEmpty()) {
			return intraday;
		}
		Map<ChargeRate.Component, ChargeRate> rates = new EnumMap<>(intraday);
		ChargeRate own = inForce(brokerCode, segment, at, side, exchange).get(ChargeRate.Component.BROKERAGE);
		if (own != null) {
			rates.put(ChargeRate.Component.BROKERAGE, own);
		}
		return rates;
	}

	/** An admin added a rate: read them all again (after the commit). */
	public void changed() {
		book.changed();
	}
}
