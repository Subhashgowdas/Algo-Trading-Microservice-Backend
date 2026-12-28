package com.algotrade.marketdata.reference;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentKind;

/**
 * What the exchange publishes about its shares and the broker's list does not say: which are ETFs, the sector
 * of each company, and the members of its indices.
 *
 * @param loadedAt null: nothing is known ({@link #NONE})
 * @param etfs     symbols of the ETFs
 * @param sectors  the sector of each company, by symbol
 * @param groups   ready-made lists (Nifty 50, Bank Nifty...)
 */
public record ReferenceLists(Instant loadedAt, Set<String> etfs, Map<String, String> sectors, List<Group> groups) {

	/** @param symbols its members, by symbol on the exchange */
	public record Group(String code, String name, Set<String> symbols) {}

	public static final ReferenceLists NONE = new ReferenceLists(null, Set.of(), Map.of(), List.of());

	/** The series at the end of a symbol traded outside the normal one, e.g. XYZ-BE. */
	private static final Pattern SERIES = Pattern.compile("^(.+)-([A-Z0-9]{2})$");
	/** Series of shares: trade-for-trade (BE, BZ), small companies (SM, ST), units of trusts (RR, IV). */
	private static final Set<String> SHARE_SERIES = Set.of("BE", "BZ", "SM", "ST", "RR", "IV");
	/** An ETF by its name, until the exchange's list is loaded. */
	private static final Pattern ETF_NAME = Pattern.compile("(?:.*\\bETF\\b.*|.*BEES)");

	public InstrumentKind kindOf(Instrument i) {
		if (i.isIndex()) {
			return InstrumentKind.INDEX;
		}
		if (i.isCommodity()) {
			return InstrumentKind.COMMODITY;
		}
		if (i.isFuture()) {
			return InstrumentKind.FUTURE;
		}
		if (i.isOption()) {
			return InstrumentKind.OPTION;
		}
		Matcher series = SERIES.matcher(i.symbol());
		if (series.matches() && !SHARE_SERIES.contains(series.group(2))) {
			return InstrumentKind.OTHER;
		}
		return isEtf(i) ? InstrumentKind.ETF : InstrumentKind.STOCK;
	}

	/** The sector of a share, or of the company a contract is on; null when the exchange gives none. */
	public String sectorOf(Instrument i) {
		if (i.isIndex() || i.isCommodity()) {
			return null;
		}
		String company = i.isFuture() || i.isOption() ? i.name() : company(i.symbol());
		return company == null ? null : sectors.get(company);
	}

	/** The symbol without its series: XYZ-BE is XYZ. */
	public static String company(String symbol) {
		Matcher series = SERIES.matcher(symbol);
		return series.matches() && SHARE_SERIES.contains(series.group(2)) ? series.group(1) : symbol;
	}

	private boolean isEtf(Instrument i) {
		return etfs.contains(company(i.symbol())) || i.name() != null && ETF_NAME.matcher(i.name()).matches();
	}
}
