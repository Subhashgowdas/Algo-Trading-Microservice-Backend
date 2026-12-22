package com.algotrade.orderservice.broker;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * An instrument's last traded price and the previous day's close, for the watchlist and the index
 * strip: the day's change is {@code lastPrice - previousClose}.
 *
 * @param previousClose null when the broker gives none (a new listing)
 * @param at when the broker was asked
 */
public record DayQuote(String instrument, BigDecimal lastPrice, BigDecimal previousClose, Instant at) {}
