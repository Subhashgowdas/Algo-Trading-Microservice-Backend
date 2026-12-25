package com.algotrade.orderservice.watchlist;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyShort;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingException;
import com.algotrade.orderservice.watchlist.WatchlistDtos.WatchlistView;

/** Five lists per user, 50 each, no doubles, in the order the user keeps them. */
class WatchlistServiceTest {

	List<WatchlistItem> rows = new ArrayList<>();
	WatchlistService watchlists;

	@BeforeEach
	void setUp() {
		WatchlistItemRepository repo = mock(WatchlistItemRepository.class);
		Comparator<WatchlistItem> order = Comparator.comparingInt(WatchlistItem::getListNo)
				.thenComparingInt(WatchlistItem::getPosition);
		when(repo.findByUserIdOrderByListNoAscPositionAsc(anyLong())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0)).sorted(order).toList());
		when(repo.findByUserIdAndListNoOrderByPositionAsc(anyLong(), anyShort())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0) && r.getListNo() == (short) a.getArgument(1))
				.sorted(order).toList());
		when(repo.findByUserIdAndListNoAndInstrument(anyLong(), anyShort(), anyString())).thenAnswer(a -> rows.stream()
				.filter(r -> r.getUserId() == (long) a.getArgument(0) && r.getListNo() == (short) a.getArgument(1)
						&& r.getInstrument().equals(a.getArgument(2)))
				.findFirst());
		when(repo.save(any())).thenAnswer(a -> {
			rows.add(a.getArgument(0));
			return a.getArgument(0);
		});
		doAnswer(a -> rows.remove(a.getArgument(0))).when(repo).delete(any());
		watchlists = new WatchlistService(repo, new MutableClock(Instant.parse("2026-12-21T04:00:00Z"),
				ZoneId.of("Asia/Kolkata")));
	}

	List<String> list(long user, int n) {
		return watchlists.lists(user).lists().get(n - 1).instruments();
	}

	@Test
	void fiveListsAlwaysAndAnInstrumentGoesToTheEnd() {
		assertThat(watchlists.lists(7).lists()).extracting(WatchlistView::number).containsExactly(1, 2, 3, 4, 5);

		watchlists.add(7, 1, "nse:infy");
		watchlists.add(7, 1, "NSE:NIFTY 50");
		watchlists.add(7, 1, "NSE:INFY");
		watchlists.add(7, 2, "NSE:TCS");
		watchlists.add(8, 1, "NSE:M&M");

		assertThat(list(7, 1)).containsExactly("NSE:INFY", "NSE:NIFTY 50");
		assertThat(list(7, 2)).containsExactly("NSE:TCS");
		assertThat(list(8, 1)).containsExactly("NSE:M&M");
	}

	@Test
	void removingAndReordering() {
		watchlists.add(7, 1, "NSE:INFY");
		watchlists.add(7, 1, "NSE:TCS");
		watchlists.add(7, 1, "BSE:SENSEX");

		watchlists.reorder(7, 1, List.of("BSE:SENSEX", "NSE:INFY", "NSE:TCS"));
		assertThat(list(7, 1)).containsExactly("BSE:SENSEX", "NSE:INFY", "NSE:TCS");

		watchlists.remove(7, 1, "NSE:INFY");
		watchlists.remove(7, 1, "NSE:NOTTHERE");
		assertThat(list(7, 1)).containsExactly("BSE:SENSEX", "NSE:TCS");

		assertThatThrownBy(() -> watchlists.reorder(7, 1, List.of("NSE:TCS")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("WATCHLIST_CHANGED"));
		assertThatThrownBy(() -> watchlists.reorder(7, 1, List.of("NSE:TCS", "NSE:TCS")))
				.isInstanceOf(TradingException.class);
	}

	@Test
	void limits() {
		for (int i = 0; i < WatchlistService.MAX_PER_LIST; i++) {
			watchlists.add(7, 3, "NSE:S" + i);
		}
		assertThatThrownBy(() -> watchlists.add(7, 3, "NSE:ONEMORE"))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("WATCHLIST_FULL"));
		watchlists.add(7, 3, "NSE:S0");
		assertThatThrownBy(() -> watchlists.add(7, 6, "NSE:INFY"))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("WATCHLIST_NOT_FOUND"));
		assertThatThrownBy(() -> watchlists.add(7, 1, "NSE:NOT AN INDEX"))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_INSTRUMENT"));
	}
}
