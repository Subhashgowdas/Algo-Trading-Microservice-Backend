package com.algotrade.notification.clients;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Lines of order-service's journal ({@code GET /internal/v1/journal}). @param next ask after this next time */
public record JournalPage(List<Line> lines, long next) {

	public record Line(long id, long userId, long planId, String type, String detail, Instant at, BigDecimal price,
			String brokerCode, String instrument, String side, int quantity) {}
}
