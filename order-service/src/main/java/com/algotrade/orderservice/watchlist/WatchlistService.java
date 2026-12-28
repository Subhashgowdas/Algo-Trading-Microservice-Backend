package com.algotrade.orderservice.watchlist;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.market.MarketNames;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Group;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Item;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Limits;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistView;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Watchlists;

/**
 * Each user's watchlists. A list is saved whole: adding, removing, moving, grouping and renaming are one save,
 * made against the version that was read, so two open screens never overwrite each other. An instrument is on
 * a list once (the first place it is given stays).
 */
@Service
public class WatchlistService {

	private final WatchlistRepository lists;
	private final WatchlistProperties limits;
	private final Clock clock;

	public WatchlistService(WatchlistRepository lists, WatchlistProperties limits, Clock clock) {
		this.lists = lists;
		this.limits = limits;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	public Watchlists all(long userId) {
		return new Watchlists(lists.findByUserIdOrderByPositionAscIdAsc(userId).stream().map(WatchlistView::of).toList(),
				new Limits(limits.maxLists(), limits.maxInstruments(), limits.maxGroups()));
	}

	@Transactional
	public WatchlistView create(long userId, WatchlistBody body) {
		List<Watchlist> kept = lists.findByUserIdOrderByPositionAscIdAsc(userId);
		if (kept.size() >= limits.maxLists()) {
			throw new TradingException(TradingError.WATCHLIST_LIMIT,
					"You can keep up to " + limits.maxLists() + " watchlists; delete one first.");
		}
		String name = freeName(kept, body.name(), null);
		int last = kept.isEmpty() ? 0 : kept.getLast().getPosition() + 1;
		return WatchlistView.of(lists.saveAndFlush(new Watchlist(userId, name, last, clean(body.groups()), clock.instant())));
	}

	/** Saves the list whole. @throws TradingException WATCHLIST_CHANGED when it is not at {@code body.version()} any more */
	@Transactional
	public WatchlistView save(long userId, long id, WatchlistBody body) {
		Watchlist list = owned(userId, id);
		if (body.version() == null || body.version() != list.getVersion()) {
			throw changed(list.getName());
		}
		String name = freeName(lists.findByUserIdOrderByPositionAscIdAsc(userId), body.name(), id);
		list.save(name, clean(body.groups()), clock.instant());
		try {
			return WatchlistView.of(lists.saveAndFlush(list));
		} catch (OptimisticLockingFailureException e) {
			throw changed(name);
		}
	}

	@Transactional
	public void delete(long userId, long id) {
		lists.delete(owned(userId, id));
	}

	/** Puts the lists in the given order; they must be exactly the user's. */
	@Transactional
	public Watchlists reorder(long userId, List<Long> ids) {
		Map<Long, Watchlist> byId = new HashMap<>();
		lists.findByUserIdOrderByPositionAscIdAsc(userId).forEach(list -> byId.put(list.getId(), list));
		if (ids.size() != byId.size() || !byId.keySet().equals(new HashSet<>(ids))) {
			throw new TradingException(TradingError.WATCHLIST_CHANGED,
					"Your watchlists have changed since they were shown: load them again.");
		}
		for (int i = 0; i < ids.size(); i++) {
			byId.get(ids.get(i)).moveTo(i);
		}
		lists.saveAllAndFlush(byId.values());
		return all(userId);
	}

	/** Names as the price calls take them, each instrument once, and no more than the limits allow. */
	private List<Group> clean(List<Group> asked) {
		if (asked.size() > limits.maxGroups()) {
			throw new TradingException(TradingError.WATCHLIST_FULL,
					"A watchlist holds up to " + limits.maxGroups() + " groups.");
		}
		Set<String> seen = new HashSet<>();
		List<Group> groups = new ArrayList<>();
		for (Group group : asked) {
			List<Item> items = new ArrayList<>();
			for (Item item : group.items()) {
				String instrument = MarketNames.normalize(item.instrument());
				if (seen.add(instrument)) {
					items.add(new Item(instrument, item.kind()));
				}
			}
			String name = group.name() == null || group.name().isBlank() ? null : group.name().trim();
			groups.add(new Group(name, group.color(), List.copyOf(items)));
		}
		if (seen.size() > limits.maxInstruments()) {
			throw new TradingException(TradingError.WATCHLIST_FULL,
					"A watchlist holds up to " + limits.maxInstruments() + " instruments; this one would have " + seen.size() + ".");
		}
		return List.copyOf(groups);
	}

	private static String freeName(List<Watchlist> kept, String asked, Long own) {
		String name = asked.trim();
		if (kept.stream().anyMatch(list -> !list.getId().equals(own) && list.getName().equalsIgnoreCase(name))) {
			throw new TradingException(TradingError.NAME_TAKEN, "You already have a watchlist named " + name + ".");
		}
		return name;
	}

	private Watchlist owned(long userId, long id) {
		return lists.findByIdAndUserId(id, userId)
				.orElseThrow(() -> new TradingException(TradingError.WATCHLIST_NOT_FOUND, "You have no such watchlist."));
	}

	private static TradingException changed(String name) {
		return new TradingException(TradingError.WATCHLIST_CHANGED,
				name + " has changed since it was shown: load it again.");
	}
}
