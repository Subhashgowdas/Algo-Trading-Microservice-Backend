package com.algotrade.marketdata.market;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import com.algotrade.marketdata.candles.Candle;

/**
 * What a share did up to the last close.
 *
 * @param averageVolume a day, over the last days asked for
 * @param high          the highest price of the year
 */
public record YearFigures(long averageVolume, BigDecimal high, BigDecimal low) {

	public static final int DAYS = 365;

	/** @param days a year of daily candles, oldest first. @param averageOver the last days the volume is averaged over */
	public static Optional<YearFigures> of(List<Candle> days, int averageOver) {
		if (days.isEmpty()) {
			return Optional.empty();
		}
		double volume = days.subList(Math.max(0, days.size() - averageOver), days.size()).stream()
				.mapToLong(Candle::volume).average().orElse(0);
		return Optional.of(new YearFigures(Math.round(volume), days.stream().map(Candle::high).reduce(BigDecimal::max).orElseThrow(),
				days.stream().map(Candle::low).reduce(BigDecimal::min).orElseThrow()));
	}
}
