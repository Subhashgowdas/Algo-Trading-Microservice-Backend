package com.algotrade.marketdata.instruments;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.function.Predicate;

/**
 * One loaded instrument list, indexed by name, by token, and by underlying and expiry for the option
 * chain (option and future maps are keyed {@code EXCHANGE|UNDERLYING}). {@code rows} keeps the list's
 * order and {@code texts} each row's search text (symbol and name in capitals), for {@link #search}.
 */
public record InstrumentList(Instant loadedAt, int count, Map<String, Instrument> byName, Map<Long, Instrument> byToken,
		Map<String, NavigableMap<LocalDate, List<Instrument>>> options,
		Map<String, NavigableMap<LocalDate, Instrument>> futures, List<Instrument> rows, List<String> texts) {

	/**
	 * What a search asks for: every word must be in the symbol or the name.
	 *
	 * @param words    in capitals; none: everything {@code wanted} takes
	 * @param exchange null: every exchange
	 * @param wanted   what else an instrument must be (its kind, a member of a list)
	 * @param today    contracts that expired before it never show
	 */
	public record Query(List<String> words, String exchange, Predicate<Instrument> wanted, LocalDate today, int limit) {

		/** Words only: any kind of instrument. */
		public Query(List<String> words, String exchange, LocalDate today, int limit) {
			this(words, exchange, i -> true, today, limit);
		}
	}

	/**
	 * The matches of {@code q}, at most {@code q.limit()}, best first: the exact symbol, then stocks and
	 * commodities, then symbols that start with the first word, NSE before other exchanges, the nearest expiry, the
	 * shortest symbol. Without words: NSE first, the nearest expiry, then A to Z.
	 */
	public List<Instrument> search(Query q) {
		ArrayList<Instrument> found = new ArrayList<>();
		for (int k = 0; k < rows.size(); k++) {
			Instrument i = rows.get(k);
			if ((q.exchange() == null || q.exchange().equals(i.exchange()))
					&& (i.expiry() == null || !i.expiry().isBefore(q.today())) && containsAll(texts.get(k), q.words())
					&& q.wanted().test(i)) {
				found.add(i);
			}
		}
		found.sort(q.words().isEmpty() ? BROWSING : bestFor(q.words().getFirst()));
		return List.copyOf(found.subList(0, Math.min(found.size(), q.limit())));
	}

	private static final Comparator<Instrument> BROWSING = Comparator
			.<Instrument, Boolean>comparing(i -> !"NSE".equals(i.exchange()))
			.thenComparing(i -> i.expiry() == null ? LocalDate.MIN : i.expiry())
			.thenComparing(Instrument::symbol);

	private static Comparator<Instrument> bestFor(String first) {
		return Comparator.<Instrument, Boolean>comparing(i -> !i.symbol().equals(first))
				.thenComparing(i -> !Instrument.SHARE.equals(i.type()) && !i.isCommodity())
				.thenComparing(i -> !i.symbol().startsWith(first))
				.thenComparing(i -> !"NSE".equals(i.exchange()))
				.thenComparing(i -> i.expiry() == null ? LocalDate.MIN : i.expiry())
				.thenComparingInt(i -> i.symbol().length())
				.thenComparing(Instrument::symbol);
	}

	private static boolean containsAll(String text, List<String> words) {
		for (String word : words) {
			if (!text.contains(word)) {
				return false;
			}
		}
		return true;
	}

	/** The search text of one row: its symbol and its name in capitals. */
	static String searchText(Instrument i) {
		return i.name() == null ? i.symbol() : i.symbol() + " " + i.name().toUpperCase(Locale.ROOT);
	}
}
