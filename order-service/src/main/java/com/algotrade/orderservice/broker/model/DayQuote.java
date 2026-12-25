package com.algotrade.orderservice.broker.model;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An instrument's last traded price and the previous day's close, for the watchlist and the index
 * strip: the day's change is {@code lastPrice - previousClose}.
 *
 * @param previousClose null when the broker gives none (a new listing)
 * @param at            when the broker was asked
 * @param source        where the price came from when it is not the account's own broker (paper: the
 *                      feed's code, or TYPED); null: the broker itself
 */
public record DayQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, Instant at, String source) {

	public DayQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, Instant at) {
		this(instrument, lastPrice, previousClose, at, null);
	}
}
