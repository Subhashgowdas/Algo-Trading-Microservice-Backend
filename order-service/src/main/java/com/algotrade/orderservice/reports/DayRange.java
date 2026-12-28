package com.algotrade.orderservice.reports;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;

/** Days a report is asked for, both included: at most {@link #MAX_DAYS}, in order, or 400 INVALID_RANGE. */
record DayRange(LocalDate from, LocalDate to) {

	static final int MAX_DAYS = 366;

	DayRange {
		if (from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= MAX_DAYS) {
			throw new TradingException(TradingError.INVALID_RANGE, "from is on or before to, at most " + MAX_DAYS + " days.");
		}
	}

	/** {@code to} is today unless given; {@code from}, {@code days} days in all. */
	static DayRange last(int days, LocalDate from, LocalDate to, LocalDate today) {
		LocalDate end = to != null ? to : today;
		return new DayRange(from != null ? from : end.minusDays(days - 1L), end);
	}

	long days() {
		return ChronoUnit.DAYS.between(from, to) + 1;
	}
}
