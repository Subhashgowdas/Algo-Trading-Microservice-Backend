package com.algotrade.orderservice.instruments;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** What {@code /api/instruments} answers. */
public final class InstrumentDtos {

	private InstrumentDtos() {}

	/**
	 * One instrument, ready for a plan: {@code instrument} is what the plan names.
	 *
	 * @param settlement     a future's or option's settlement at expiry, CASH or PHYSICAL; null for shares, or a
	 *                       contract the list gives no rule for
	 * @param settlementSpot the NSE or BSE instrument whose close it settles on; null when none is given
	 * @param kind           what it is to a trader (null: not said)
	 * @param sector         the company's sector, a contract's too; null when the exchange gives none
	 * @param brokerSymbol   what the broker calls it, when the list says
	 * @param contractSize   exchange units in one quantity (MCX CRUDEOIL 100); null when the list does not say
	 * @param contract       a commodity (MCX:CRUDEOIL) only: the contract it stands for now, which is what is traded
	 */
	public record InstrumentView(String instrument, String exchange, String symbol, String name,
			String instrumentType, String segment, LocalDate expiry, BigDecimal strike, BigDecimal tickSize,
			int lotSize, String settlement, String settlementSpot, InstrumentKind kind, String sector, String brokerSymbol,
			BigDecimal contractSize, String contract) {

		/** An instrument the list gives no settlement rule for (shares, or one read without it). */
		public InstrumentView(String instrument, String exchange, String symbol, String name, String instrumentType,
				String segment, LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize) {
			this(instrument, exchange, symbol, name, instrumentType, segment, expiry, strike, tickSize, lotSize, null,
					null, null, null, null, null, null);
		}
	}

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

	/**
	 * What to look for: words, or everything of a kind or of a ready-made list.
	 *
	 * @param words    in capitals, at most 4; none: all that the rest allows
	 * @param exchange null: every exchange
	 * @param kinds    none: every kind
	 * @param group    a ready-made list's code (NIFTY_50), or null
	 */
	public record SearchRequest(List<String> words, String exchange, Set<InstrumentKind> kinds, String group, int limit) {}

	/** A ready-made list to add from: its code (for a search), the name shown, and how many are on it. */
	public record GroupView(String code, String name, int count) {}

	/** The matches, best first, and the state of the list they come from. */
	public record SearchResult(List<InstrumentView> items, ListStatus list) {}
}
