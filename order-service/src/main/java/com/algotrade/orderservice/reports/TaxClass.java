package com.algotrade.orderservice.reports;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import com.algotrade.orderservice.charges.Segment;
import com.algotrade.orderservice.trading.TradePlan;

/** Under which head a closed trade counts for income tax in India. */
public enum TaxClass {
	/** Shares bought and sold on the same day, whatever the product: speculative business income. */
	INTRADAY,
	/** Shares held up to twelve months. */
	SHORT_TERM,
	/** Shares held longer than twelve months. */
	LONG_TERM,
	/** Futures and options: non-speculative business income. */
	DERIVATIVES;

	private static final int LONG_TERM_MONTHS = 12;

	static TaxClass of(TradePlan plan, ZoneId zone) {
		return of(Segment.of(plan.getInstrument(), plan.getProduct()), plan.getEntryFilledAt(), plan.getClosedAt(), zone);
	}

	static TaxClass of(Segment segment, Instant opened, Instant closed, ZoneId zone) {
		if (segment != Segment.EQ_INTRADAY && (segment == null || !segment.isDelivery())) {
			return DERIVATIVES;
		}
		LocalDate from = LocalDate.ofInstant(opened == null ? closed : opened, zone);
		LocalDate to = LocalDate.ofInstant(closed, zone);
		if (from.equals(to)) {
			return INTRADAY;
		}
		return to.isAfter(from.plusMonths(LONG_TERM_MONTHS)) ? LONG_TERM : SHORT_TERM;
	}
}
