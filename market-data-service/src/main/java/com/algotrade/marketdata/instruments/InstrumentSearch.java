package com.algotrade.marketdata.instruments;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.reference.ReferenceIndex;
import com.algotrade.marketdata.reference.ReferenceLists;
import com.algotrade.marketdata.reference.ReferenceLists.Group;

/**
 * Finds instruments by words, by kind (stocks, ETFs, indices, futures, options) and by ready-made list (Nifty
 * 50, Bank Nifty, stocks with futures and options): the broker's list with what the exchange says about it.
 */
public class InstrumentSearch {

	/** The ready-made list this service works out itself, from the broker's futures. */
	static final String FNO_STOCKS = "FNO";
	private static final String FNO_NAME = "F&O stocks";
	private static final String FNO_KEY = "NFO|";
	private static final String SHARES = "NSE";

	/**
	 * @param words in capitals; none: everything of the kinds or the group
	 * @param kinds none: every kind
	 * @param group a ready-made list's code, or null
	 */
	public record Request(List<String> words, String exchange, Set<InstrumentKind> kinds, String group, int limit) {}

	private final InstrumentCatalog catalog;
	private final ReferenceIndex reference;
	private final Clock clock;

	public InstrumentSearch(InstrumentCatalog catalog, ReferenceIndex reference, Clock clock) {
		this.catalog = catalog;
		this.reference = reference;
		this.clock = clock;
	}

	/** @throws MarketDataException NOT_FOUND when there is no such ready-made list */
	public List<Instrument> search(long userId, Request request) {
		ReferenceLists lists = reference.current();
		Predicate<Instrument> wanted = request.kinds().isEmpty() ? i -> true
				: i -> request.kinds().contains(lists.kindOf(i));
		if (request.group() != null) {
			Set<String> members = members(lists, request.group());
			wanted = wanted.and(i -> SHARES.equals(i.exchange()) && !i.isIndex() && members.contains(i.symbol()));
		}
		return catalog.search(userId, new InstrumentList.Query(request.words(), request.exchange(), wanted,
				LocalDate.now(clock), request.limit()));
	}

	/** The ready-made lists there are now, F&O stocks last. */
	public List<Group> groups() {
		List<Group> groups = new ArrayList<>(reference.current().groups());
		Set<String> fno = fnoStocks();
		if (!fno.isEmpty()) {
			groups.add(new Group(FNO_STOCKS, FNO_NAME, fno));
		}
		return groups;
	}

	/** What the exchange says about the instruments, as loaded now. */
	public ReferenceLists reference() {
		return reference.current();
	}

	private Set<String> members(ReferenceLists lists, String code) {
		if (FNO_STOCKS.equals(code)) {
			return fnoStocks();
		}
		return lists.groups().stream().filter(g -> g.code().equals(code)).findFirst().map(Group::symbols)
				.orElseThrow(() -> MarketDataException.notFound("There is no ready-made list " + code + "."));
	}

	private Set<String> fnoStocks() {
		return catalog.loaded().map(list -> {
			Set<String> stocks = new TreeSet<>();
			for (String key : list.futures().keySet()) {
				if (key.startsWith(FNO_KEY)) {
					String name = key.substring(FNO_KEY.length());
					Instrument share = list.byName().get(SHARES + ":" + name);
					if (share != null && !share.isIndex()) {
						stocks.add(name);
					}
				}
			}
			return stocks;
		}).orElseGet(TreeSet::new);
	}
}
