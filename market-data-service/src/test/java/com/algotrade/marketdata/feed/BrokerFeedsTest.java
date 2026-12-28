package com.algotrade.marketdata.feed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.security.brokersession.BrokerSession;

/** Which broker answers an account. */
class BrokerFeedsTest {

	final BrokerFeed zerodha = TestFeeds.zerodha().feed();
	final BrokerFeed fyers = TestFeeds.fyers(true).feed();
	final BrokerFeeds feeds = new BrokerFeeds(List.of(zerodha, fyers), List.of("ZERODHA"));

	private static void login(BrokerFeed feed) {
		when(feed.access().find(7)).thenReturn(Optional.of(new BrokerSession("k", "t")));
	}

	@Test
	void aBrokersAccountIsAnsweredByThatBrokerEvenWhenItsDataIsOff() {
		login(zerodha);
		assertThat(feeds.of("fyers", 7)).isSameAs(fyers);
		BrokerFeed off = TestFeeds.fyers(false).feed();
		assertThat(new BrokerFeeds(List.of(zerodha, off), List.of()).of("FYERS", 7)).isSameAs(off); // it says itself that it is off
		assertThatThrownBy(() -> feeds.of("UPSTOX", 7)).isInstanceOf(MarketDataException.class).hasMessageContaining("ZERODHA, FYERS");
	}

	@Test
	void aBrokerWhoseDataIsOffIsAnsweredByTheOneSetForItAndOnlyThen() {
		BrokerFeed off = TestFeeds.fyers(false).feed();
		assertThat(new BrokerFeeds(List.of(zerodha, off), List.of(), Map.of("FYERS", "zerodha")).of("FYERS", 7)).isSameAs(zerodha);
		assertThat(new BrokerFeeds(List.of(zerodha, off), List.of(), Map.of("FYERS", "")).of("FYERS", 7)).isSameAs(off);
		assertThat(new BrokerFeeds(List.of(zerodha, fyers), List.of(), Map.of("FYERS", "ZERODHA")).of("FYERS", 7)).isSameAs(fyers);
		assertThatThrownBy(() -> new BrokerFeeds(List.of(zerodha), List.of(), Map.of("ZERODHA", "UPSTOX")))
				.hasMessageContaining("app.prices-from");
	}

	@Test
	void aPaperAccountTradesOnTheFirstBrokerTheUserIsLoggedInTo() {
		assertThat(feeds.of("PAPER", 7)).isSameAs(zerodha); // neither
		login(fyers);
		assertThat(feeds.of("PAPER", 7)).isSameAs(fyers);
		assertThat(feeds.of(null, 7)).isSameAs(fyers);
		login(zerodha);
		assertThat(feeds.of("PAPER", 7)).isSameAs(zerodha);
		assertThat(new BrokerFeeds(List.of(zerodha, fyers), List.of("FYERS", "ZERODHA")).of("PAPER", 7)).isSameAs(fyers);
	}

	@Test
	void aLoginThatCannotBeReadIsNone() {
		doThrow(new MarketDataException(Reason.UNAVAILABLE, "broker-service is away")).when(zerodha.access()).find(7);
		login(fyers);
		assertThat(feeds.of("PAPER", 7)).isSameAs(fyers);
	}

	@Test
	void anUnknownBrokerInTheOrderStopsTheStart() {
		assertThatThrownBy(() -> new BrokerFeeds(List.of(zerodha), List.of("UPSTOX"))).hasMessageContaining("app.feed-order");
	}

	@Test
	void oneBrokersTroubleLeavesTheOthersRunningAndOneThatIsOffIsLeftAlone() {
		doThrow(new IllegalStateException("broken")).when(zerodha.upkeep()).connect();
		BrokerFeed off = TestFeeds.fyers(false).feed();
		new FeedSchedule(feeds).connect();
		verify(fyers.upkeep()).connect();
		new FeedSchedule(new BrokerFeeds(List.of(off), List.of())).connect();
		verify(off.upkeep(), org.mockito.Mockito.never()).connect();
	}
}
