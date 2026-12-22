package com.algotrade.orderservice.instruments;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** What {@code /api/instruments} answers. */
public final class InstrumentDtos {

	private InstrumentDtos() {}

	/** One instrument, ready for a plan: {@code instrument} is what the plan names. */
	public record InstrumentView(String instrument, String exchange, String symbol, String name,
			String instrumentType, String segment, LocalDate expiry, BigDecimal strike, BigDecimal tickSize,
			int lotSize) {}

	/**
	 * The state of a broker's list.
	 *
	 * @param loadedAt null when it was never loaded
	 * @param fresh    loaded since the broker's latest list came out
	 * @param loading  a download is under way
	 * @param problem  why the last download failed (e.g. not logged in to Zerodha), or null
	 */
	public record ListStatus(String brokerCode, Instant loadedAt, int count, boolean fresh, boolean loading,
			String problem) {}

	/** The matches, best first, and the state of the list they come from. */
	public record SearchResult(List<InstrumentView> items, ListStatus list) {}
}
