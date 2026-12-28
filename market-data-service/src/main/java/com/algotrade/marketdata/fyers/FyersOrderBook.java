package com.algotrade.marketdata.fyers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import com.algotrade.marketdata.ticks.Tick.Depth;

/**
 * One instrument's 50 levels a side as Fyers sends them: all of it first (a snapshot), then only what changed, each
 * level by its place in the book.
 */
final class FyersOrderBook {

	static final int LEVELS = 50;
	/** Prices are in paise. */
	private static final int DECIMALS = 2;

	private static final class Side {
		final long[] price = new long[LEVELS];
		final long[] quantity = new long[LEVELS];
		final int[] orders = new int[LEVELS];

		/** MarketLevel: price = 1, qty = 2, nord = 3, num = 4, each left out when it did not change. */
		void read(ProtoFields level) {
			Long newPrice = null;
			Long newQuantity = null;
			Long newOrders = null;
			int place = -1;
			while (level.next()) {
				switch (level.field()) {
					case 1 -> newPrice = level.wrapped();
					case 2 -> newQuantity = level.wrapped();
					case 3 -> newOrders = level.wrapped();
					case 4 -> place = (int) level.wrapped();
					default -> { }
				}
			}
			if (place < 0 || place >= LEVELS) {
				return;
			}
			price[place] = newPrice == null ? price[place] : newPrice;
			quantity[place] = newQuantity == null ? quantity[place] : newQuantity;
			orders[place] = newOrders == null ? orders[place] : newOrders.intValue();
		}

		List<Depth> levels(Comparator<BigDecimal> bestFirst) {
			List<Depth> levels = new ArrayList<>(LEVELS);
			for (int i = 0; i < LEVELS; i++) {
				if (price[i] > 0 && quantity[i] > 0) {
					levels.add(new Depth(BigDecimal.valueOf(price[i], DECIMALS), quantity[i], orders[i]));
				}
			}
			levels.sort(Comparator.comparing(Depth::price, bestFirst));
			return List.copyOf(levels);
		}
	}

	private Side bids = new Side();
	private Side asks = new Side();

	/** Depth: tbq = 1, tsq = 2, asks = 3, bids = 4. */
	void read(ProtoFields depth, boolean snapshot) {
		if (snapshot) {
			bids = new Side();
			asks = new Side();
		}
		while (depth.next()) {
			switch (depth.field()) {
				case 3 -> asks.read(depth.message());
				case 4 -> bids.read(depth.message());
				default -> { }
			}
		}
	}

	List<Depth> bids() {
		return bids.levels(Comparator.reverseOrder());
	}

	List<Depth> asks() {
		return asks.levels(Comparator.naturalOrder());
	}
}
