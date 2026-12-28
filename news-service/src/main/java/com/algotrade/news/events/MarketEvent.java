package com.algotrade.news.events;

import java.time.LocalDate;

/**
 * Something that happens to a share on a day: for a corporate action the day it trades without it (the ex-date).
 *
 * @param symbol its NSE symbol; null when it is not a main-board share
 */
public record MarketEvent(String source, EventKind kind, LocalDate date, String company, String symbol, String detail) {}
