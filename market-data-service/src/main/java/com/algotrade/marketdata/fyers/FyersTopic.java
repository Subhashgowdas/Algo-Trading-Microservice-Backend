package com.algotrade.marketdata.fyers;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Numbers;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.Tick.Depth;

/**
 * What the price socket has said so far of one topic: a share's or contract's prices ({@code sf}), an index's
 * ({@code if}) or five levels of depth ({@code dp}). A snapshot gives every value; an update only those that changed,
 * so the last ones are kept here.
 */
final class FyersTopic {

	static final String PRICES = "sf";
	static final String INDEX = "if";
	static final String DEPTH = "dp";

	private static final int LEVELS = 5;

	/** Where each value of a share or contract is. */
	private static final class Share {
		static final int LAST = 0;
		static final int VOLUME = 1;
		static final int TRADED_AT = 2;
		static final int SENT_AT = 3;
		static final int BID_SIZE = 4;
		static final int ASK_SIZE = 5;
		static final int BID = 6;
		static final int ASK = 7;
		static final int LAST_QUANTITY = 8;
		static final int BUYING = 9;
		static final int SELLING = 10;
		static final int AVERAGE = 11;
		static final int OPEN_INTEREST = 12;
		static final int LOW = 13;
		static final int HIGH = 14;
		static final int OPEN = 19;
		static final int CLOSE = 20;
	}

	/** Where each value of an index is. */
	private static final class Index {
		static final int LAST = 0;
		static final int CLOSE = 1;
		static final int SENT_AT = 2;
		static final int HIGH = 3;
		static final int LOW = 4;
		static final int OPEN = 5;
	}

	private final String name;
	private final int multiplier;
	private final int precision;
	private int[] values;

	FyersTopic(FyersWire.Record snapshot) {
		this.name = snapshot.name();
		this.multiplier = Math.max(1, snapshot.multiplier());
		this.precision = snapshot.precision();
		this.values = snapshot.values();
	}

	String name() {
		return name;
	}

	boolean isDepth() {
		return name.startsWith(DEPTH);
	}

	/** @return whether anything changed */
	boolean update(int[] changed) {
		boolean any = false;
		if (changed.length > values.length) {
			int had = values.length;
			values = Arrays.copyOf(values, changed.length);
			Arrays.fill(values, had, values.length, FyersWire.ABSENT);
		}
		for (int i = 0; i < changed.length; i++) {
			if (changed[i] != FyersWire.ABSENT && changed[i] != values[i]) {
				values[i] = changed[i];
				any = true;
			}
		}
		return any;
	}

	/** Bids, then asks, best first. */
	List<List<Depth>> depth() {
		return List.of(levels(0), levels(LEVELS));
	}

	private List<Depth> levels(int side) {
		List<Depth> levels = new ArrayList<>(LEVELS);
		for (int i = side; i < side + LEVELS; i++) {
			BigDecimal price = price(i);
			Long orders = whole(i + 4 * LEVELS);
			levels.add(new Depth(price == null ? BigDecimal.ZERO : price, orZero(whole(i + 2 * LEVELS)), (int) orZero(orders)));
		}
		return List.copyOf(levels);
	}

	/** Not of depth. @param depth its five levels when they are streamed too, else null: the best of each side */
	Tick tick(long token, List<List<Depth>> depth, Instant receivedAt) {
		if (name.startsWith(INDEX)) {
			// An index has no more than this: it is full as it is.
			return new Tick(token, price(Index.LAST), null, null, null, null, null, price(Index.OPEN), price(Index.HIGH), price(Index.LOW),
					price(Index.CLOSE), null, null, null, null, time(Index.SENT_AT), null, null, Mode.FULL, Tick.STREAM, receivedAt);
		}
		Long oi = whole(Share.OPEN_INTEREST);
		return new Tick(token, price(Share.LAST), whole(Share.LAST_QUANTITY), price(Share.AVERAGE), whole(Share.VOLUME),
				whole(Share.BUYING), whole(Share.SELLING), price(Share.OPEN), price(Share.HIGH), price(Share.LOW),
				price(Share.CLOSE), time(Share.TRADED_AT), oi == null || oi == 0 ? null : oi, null, null, time(Share.SENT_AT),
				depth != null ? depth.getFirst() : best(Share.BID, Share.BID_SIZE),
				depth != null ? depth.getLast() : best(Share.ASK, Share.ASK_SIZE), depth != null ? Mode.FULL : Mode.QUOTE,
				Tick.STREAM, receivedAt);
	}

	private List<Depth> best(int price, int size) {
		BigDecimal value = price(price);
		return value == null || value.signum() <= 0 ? List.of() : List.of(new Depth(value, orZero(whole(size)), 0));
	}

	private BigDecimal price(int at) {
		if (at >= values.length || values[at] == FyersWire.ABSENT) {
			return null;
		}
		BigDecimal value = BigDecimal.valueOf(values[at], precision);
		return Numbers.plain(multiplier == 1 ? value : value.divide(BigDecimal.valueOf(multiplier), MathContext.DECIMAL64));
	}

	/** A count: never negative, so one over 2^31 comes as a negative number. */
	private Long whole(int at) {
		return at >= values.length || values[at] == FyersWire.ABSENT ? null : Long.valueOf(Integer.toUnsignedLong(values[at]));
	}

	private Instant time(int at) {
		Long seconds = whole(at);
		return seconds == null || seconds == 0 ? null : Instant.ofEpochSecond(seconds);
	}

	private static long orZero(Long value) {
		return value == null ? 0 : value;
	}
}
