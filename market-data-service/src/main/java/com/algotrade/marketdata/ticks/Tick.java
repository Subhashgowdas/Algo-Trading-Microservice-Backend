package com.algotrade.marketdata.ticks;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The latest market state of one instrument, from the broker's live stream or its quote API. Fields a mode
 * does not carry are null (see {@link Mode}).
 *
 * @param close       the previous day's close (what brokers call "close" during the day)
 * @param bids        the best buy levels, best first: five in FULL, only the first in QUOTE where the broker has it
 * @param asks        the best sell levels, best first, likewise
 * @param source      STREAM (ticker) or REST (quote API)
 * @param receivedAt  when this service got it
 */
public record Tick(long token, BigDecimal lastPrice, Long lastQuantity, BigDecimal averagePrice, Long volume,
		Long buyQuantity, Long sellQuantity, BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
		Instant lastTradeTime, Long oi, Long oiDayHigh, Long oiDayLow, Instant exchangeTime, List<Depth> bids,
		List<Depth> asks, Mode mode, String source, Instant receivedAt) {

	public static final String STREAM = "STREAM";
	public static final String REST = "REST";

	/** One depth level. */
	public record Depth(BigDecimal price, long quantity, int orders) {}

	/** An order book and nothing else, from the broker's own stream of them. */
	public static Tick depth(long token, List<Depth> bids, List<Depth> asks, Instant receivedAt) {
		return new Tick(token, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, bids, asks,
				Mode.FULL, STREAM, receivedAt);
	}

	/** This tick with another order book. */
	public Tick withDepth(List<Depth> bids, List<Depth> asks) {
		return new Tick(token, lastPrice, lastQuantity, averagePrice, volume, buyQuantity, sellQuantity, open, high, low, close,
				lastTradeTime, oi, oiDayHigh, oiDayLow, exchangeTime, bids, asks, mode, source, receivedAt);
	}

	/** This tick's fields over {@code older}'s: a lighter mode does not erase what a fuller one gave. */
	public Tick over(Tick older) {
		if (older == null || older.token != token) {
			return this;
		}
		return new Tick(token, or(lastPrice, older.lastPrice), or(lastQuantity, older.lastQuantity),
				or(averagePrice, older.averagePrice), or(volume, older.volume), or(buyQuantity, older.buyQuantity),
				or(sellQuantity, older.sellQuantity), or(open, older.open), or(high, older.high), or(low, older.low),
				or(close, older.close), or(lastTradeTime, older.lastTradeTime), or(oi, older.oi),
				or(oiDayHigh, older.oiDayHigh), or(oiDayLow, older.oiDayLow), or(exchangeTime, older.exchangeTime),
				or(bids, older.bids), or(asks, older.asks), Mode.max(mode, older.mode), source, receivedAt);
	}

	/** The time the price is of: the exchange's, else the last trade's, else when it arrived. */
	public Instant at() {
		return exchangeTime != null ? exchangeTime : lastTradeTime != null ? lastTradeTime : receivedAt;
	}

	/** Best bid, or null. */
	public Depth bestBid() {
		return bids == null || bids.isEmpty() ? null : bids.getFirst();
	}

	/** Best ask, or null. */
	public Depth bestAsk() {
		return asks == null || asks.isEmpty() ? null : asks.getFirst();
	}

	private static <T> T or(T a, T b) {
		return a != null ? a : b;
	}
}
