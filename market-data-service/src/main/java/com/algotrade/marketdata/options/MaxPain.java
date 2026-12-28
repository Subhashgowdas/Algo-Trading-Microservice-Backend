package com.algotrade.marketdata.options;

import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;

/** The strike at which option writers would pay the least if the underlying settled there. */
final class MaxPain {

	private MaxPain() {}

	/** @param oi the open interest of the call and of the put at each strike; null when there is none */
	static BigDecimal of(Map<BigDecimal, long[]> oi) {
		BigDecimal best = null;
		double least = Double.MAX_VALUE;
		for (BigDecimal candidate : new TreeMap<>(oi).keySet()) {
			double x = candidate.doubleValue();
			double pain = 0;
			for (Map.Entry<BigDecimal, long[]> e : oi.entrySet()) {
				double k = e.getKey().doubleValue();
				pain += e.getValue()[0] * Math.max(0, x - k) + e.getValue()[1] * Math.max(0, k - x);
			}
			if (pain < least) {
				least = pain;
				best = candidate;
			}
		}
		return best;
	}
}
