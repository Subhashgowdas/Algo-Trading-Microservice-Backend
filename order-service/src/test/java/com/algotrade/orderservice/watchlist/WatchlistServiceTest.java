package com.algotrade.orderservice.watchlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.instruments.InstrumentKind;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingError;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Group;
import com.algotrade.orderservice.watchlist.WatchlistDtos.Item;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistBody;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistView;

/** Named lists saved whole, each instrument once, never over a newer save, within the limits. */
class WatchlistServiceTest {

	static final long USER = 7;
	final List<Watchlist> rows = new ArrayList<>();
	final WatchlistRepository repo = mock(WatchlistRepository.class);
	WatchlistService watchlists;

	@BeforeEach
	void setUp() {
		when(repo.findByUserIdOrderByPositionAscIdAsc(anyLong())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0))
				.sorted(Comparator.comparingInt(Watchlist::getPosition)).toList());
		when(repo.findByIdAndUserId(anyLong(), anyLong())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getId() == (long) a.getArgument(0) && r.getUserId() == (long) a.getArgument(1)).findFirst());
		when(repo.saveAndFlush(any())).thenAnswer(a -> stored(a.getArgument(0)));
		doAnswer(a -> rows.remove(a.getArgument(0))).when(repo).delete(any());
		watchlists = new WatchlistService(repo, new WatchlistProperties(3, 5, 2),
				new MutableClock(Instant.parse("2026-12-26T04:00:00Z"), ZoneId.of("Asia/Kolkata")));
	}

	/** What the database does on a save: an id for a new row, the next version for one it has. */
	private Watchlist stored(Watchlist list) {
		if (list.getId() == null) {
			ReflectionTestUtils.setField(list, "id", 100L + rows.size());
			rows.add(list);
		} else {
			ReflectionTestUtils.setField(list, "version", list.getVersion() + 1);
		}
		return list;
	}

	static Group group(String name, String... instruments) {
		return new Group(name, name == null ? null : "blue",
				List.of(instruments).stream().map(i -> new Item(i, InstrumentKind.STOCK)).toList());
	}

	static WatchlistBody body(String name, Long version, Group... groups) {
		return new WatchlistBody(name, version, List.of(groups));
	}

	static List<String> instruments(WatchlistView list) {
		return list.groups().stream().flatMap(g -> g.items().stream()).map(Item::instrument).toList();
	}

	static void refused(TradingError error, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(TradingException.class,
				e -> assertThat(e.getError()).isEqualTo(error));
	}

	@Test
	void aListIsSavedWholeAndEachInstrumentIsOnItOnce() {
		WatchlistView made = watchlists.create(USER, body(" Swing ", null, group(null, "nse:infy", "NSE:NIFTY  50"),
				group(" Core ", "NSE:TCS", "NSE:INFY")));

		assertThat(made.name()).isEqualTo("Swing");
		assertThat(instruments(made)).containsExactly("NSE:INFY", "NSE:NIFTY 50", "NSE:TCS");
		assertThat(made.groups()).extracting(Group::name).containsExactly(null, "Core");

		WatchlistView saved = watchlists.save(USER, made.id(), body("Swing", made.version(), group(null, "NSE:TCS")));
		assertThat(instruments(saved)).containsExactly("NSE:TCS");
		assertThat(watchlists.all(USER).lists()).containsExactly(saved);
		assertThat(watchlists.all(8).lists()).as("another user's").isEmpty();
	}

	@Test
	void aListChangedSinceItWasReadIsNotOverwritten() {
		WatchlistView made = watchlists.create(USER, body("Swing", null, group(null, "NSE:INFY")));
		watchlists.save(USER, made.id(), body("Swing", made.version(), group(null, "NSE:TCS")));

		refused(TradingError.WATCHLIST_CHANGED,
				() -> watchlists.save(USER, made.id(), body("Swing", made.version(), group(null))));
		refused(TradingError.WATCHLIST_CHANGED, () -> watchlists.save(USER, made.id(), body("Swing", null, group(null))));
		doThrow(new OptimisticLockingFailureException("at the same moment")).when(repo).saveAndFlush(any());
		refused(TradingError.WATCHLIST_CHANGED,
				() -> watchlists.save(USER, made.id(), body("Swing", made.version() + 1, group(null))));
	}

	@Test
	void listsMoveAsASetAndOnlyTheirOwnerReachesThem() {
		long a = watchlists.create(USER, body("A", null)).id();
		long b = watchlists.create(USER, body("B", null)).id();

		assertThat(watchlists.reorder(USER, List.of(b, a)).lists()).extracting(WatchlistView::name).containsExactly("B", "A");
		refused(TradingError.WATCHLIST_CHANGED, () -> watchlists.reorder(USER, List.of(a)));
		refused(TradingError.WATCHLIST_CHANGED, () -> watchlists.reorder(USER, List.of(a, a)));
		refused(TradingError.WATCHLIST_NOT_FOUND, () -> watchlists.save(8, a, body("A", 0L)));
		refused(TradingError.WATCHLIST_NOT_FOUND, () -> watchlists.delete(8, a));
		watchlists.delete(USER, a);
		assertThat(watchlists.all(USER).lists()).extracting(WatchlistView::name).containsExactly("B");
	}

	@Test
	void namesAreUniqueAndTheLimitsHold() {
		watchlists.create(USER, body("A", null));
		long b = watchlists.create(USER, body("B", null)).id();
		refused(TradingError.NAME_TAKEN, () -> watchlists.create(USER, body("a", null)));
		refused(TradingError.NAME_TAKEN, () -> watchlists.save(USER, b, body("A", 0L)));
		refused(TradingError.INVALID_INSTRUMENT, () -> watchlists.save(USER, b, body("B", 0L, group(null, "INFY"))));
		refused(TradingError.WATCHLIST_FULL, () -> watchlists.save(USER, b,
				body("B", 0L, group(null, IntStream.range(0, 6).mapToObj(i -> "NSE:S" + i).toArray(String[]::new)))));
		refused(TradingError.WATCHLIST_FULL, () -> watchlists.save(USER, b, body("B", 0L, group("1"), group("2"), group("3"))));
		watchlists.create(USER, body("C", null));
		refused(TradingError.WATCHLIST_LIMIT, () -> watchlists.create(USER, body("D", null)));
	}

	@Test
	void groupsAreStoredAsTheyWereSent() {
		GroupsJson json = new GroupsJson();
		List<Group> groups = List.of(group(null, "NSE:INFY"), new Group("Indices", "amber",
				List.of(new Item("NSE:NIFTY 50", InstrumentKind.INDEX))));
		assertThat(json.convertToEntityAttribute(json.convertToDatabaseColumn(groups))).isEqualTo(groups);
	}
}
