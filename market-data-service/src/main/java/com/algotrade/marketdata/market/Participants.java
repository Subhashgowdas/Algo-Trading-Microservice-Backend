package com.algotrade.marketdata.market;

import java.time.LocalDate;
import java.util.List;

/**
 * Who holds the open derivative positions of the NSE at the end of a day, in contracts.
 *
 * @param rows clients, domestic and foreign institutions, and the brokers' own books
 */
public record Participants(LocalDate date, List<Row> rows) {

	public enum Who { CLIENT, DII, FII, PRO }

	public record Side(long bought, long sold) {}

	public record Row(Who who, Side indexFutures, Side stockFutures, Side indexCalls, Side indexPuts) {}
}
