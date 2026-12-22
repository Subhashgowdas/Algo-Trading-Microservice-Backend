package com.algotrade.orderservice.discipline;

import java.time.Instant;

/**
 * Today's times for an intraday (MIS) plan on its exchange: new entries until {@code entriesUntil};
 * AlgoTrade closes the position at {@code exitAt}; the broker squares it off at {@code squareOffAt}
 * (and cancels its stop and target with it, which is why we close first).
 */
public record Intraday(Instant entriesUntil, Instant exitAt, Instant squareOffAt) {}
