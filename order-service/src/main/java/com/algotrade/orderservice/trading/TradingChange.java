package com.algotrade.orderservice.trading;

import java.time.Instant;

/**
 * Something happened to a user's plan or order on the bound side (paper or live): published with the journal line that says it, inside the same
 * transaction, so a listener after the commit never hears of a change that did not happen.
 *
 * @param orderId null: the plan itself
 */
public record TradingChange(long userId, long planId, Long orderId, JournalEvent type, Instant at) {}
