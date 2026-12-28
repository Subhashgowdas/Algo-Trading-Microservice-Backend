package com.algotrade.notification.clients;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Price alerts that were crossed ({@code GET /internal/v1/price-alerts}). */
public record PriceAlertPage(List<Told> lines, long next) implements Page<PriceAlertPage.Told> {

	/** @param rising crossed from below */
	public record Told(long id, long userId, String brokerCode, String instrument, BigDecimal price, BigDecimal lastPrice,
			boolean rising, Instant at) {}
}
