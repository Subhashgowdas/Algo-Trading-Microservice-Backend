package com.algotrade.orderservice.watchlist;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.market.MarketNames;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Watchlists;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistView;

/**
 * Each user's five watchlists. Adding what is already on the list changes nothing; a list holds
 * at most {@link #MAX_PER_LIST}, so one price call covers it and the index strip.
 */
@Service
public class WatchlistService {

	public static final int LISTS = 5;
	public static final int MAX_PER_LIST = 50;

	private final WatchlistItemRepository items;
	private final Clock clock;

	public WatchlistService(WatchlistItemRepository items, Clock clock) {
		this.items = items;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public Watchlists lists(long userId) {
		Map<Short, List<String>> byList = items.findByUserIdOrderByListNoAscPositionAsc(userId).stream()
				.collect(Collectors.groupingBy(WatchlistItem::getListNo,
						Collectors.mapping(WatchlistItem::getInstrument, Collectors.toList())));
		List<WatchlistView> lists = IntStream.rangeClosed(1, LISTS)
				.mapToObj(n -> new WatchlistView(n, byList.getOrDefault((short) n, List.of())))
				.toList();
		return new Watchlists(lists, MAX_PER_LIST);
	}

	@Transactional
	public Watchlists add(long userId, int list, String raw) {
		short n = listNo(list);
		String instrument = MarketNames.normalize(raw);
		if (items.findByUserIdAndListNoAndInstrument(userId, n, instrument).isEmpty()) {
			List<WatchlistItem> current = items.findByUserIdAndListNoOrderByPositionAsc(userId, n);
			if (current.size() >= MAX_PER_LIST) {
				throw new TradingException(TradingError.WATCHLIST_FULL,
						"Watchlist " + list + " already has " + MAX_PER_LIST + " instruments: remove one first.");
			}
			int next = current.isEmpty() ? 0 : current.getLast().getPosition() + 1;
			items.save(new WatchlistItem(userId, n, instrument, next, clock.instant()));
		}
		return lists(userId);
	}

	@Transactional
	public Watchlists remove(long userId, int list, String raw) {
		short n = listNo(list);
		String instrument = MarketNames.normalize(raw);
		items.findByUserIdAndListNoAndInstrument(userId, n, instrument).ifPresent(items::delete);
		return lists(userId);
	}

	/** Puts the list in the given order; the instruments must be exactly the ones on it. */
	@Transactional
	public Watchlists reorder(long userId, int list, List<String> raw) {
		short n = listNo(list);
		List<String> wanted = new ArrayList<>(raw.stream().map(MarketNames::normalize).toList());
		List<WatchlistItem> current = items.findByUserIdAndListNoOrderByPositionAsc(userId, n);
		boolean same = wanted.size() == current.size() && new HashSet<>(wanted).size() == wanted.size()
				&& new HashSet<>(wanted).equals(current.stream().map(WatchlistItem::getInstrument)
						.collect(Collectors.toSet()));
		if (!same) {
			throw new TradingException(TradingError.WATCHLIST_CHANGED,
					"Watchlist " + list + " has changed since it was shown: load it again.");
		}
		Map<String, WatchlistItem> byName = current.stream()
				.collect(Collectors.toMap(WatchlistItem::getInstrument, i -> i));
		for (int i = 0; i < wanted.size(); i++) {
			byName.get(wanted.get(i)).moveTo(i);
		}
		return lists(userId);
	}

	private static short listNo(int list) {
		if (list < 1 || list > LISTS) {
			throw new TradingException(TradingError.WATCHLIST_NOT_FOUND, "Watchlists are numbered 1 to " + LISTS + ".");
		}
		return (short) list;
	}
}
