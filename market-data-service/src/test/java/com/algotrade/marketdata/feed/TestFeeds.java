package com.algotrade.marketdata.feed;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.fyers.FyersFeed;
import com.algotrade.marketdata.instruments.InstrumentSearch;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.market.MarketScan;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.OptionHistory;
import com.algotrade.marketdata.options.OptionScan;
import com.algotrade.marketdata.options.Underlyings;
import com.algotrade.marketdata.port.CandleHistory;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.TickStream;
import com.algotrade.marketdata.stream.QuoteReader;
import com.algotrade.marketdata.stream.StreamHub;

/** Feeds for the controllers' tests: every part a mock, unless a test brings its own. */
public final class TestFeeds {

	private final BrokerAccess access = mock(BrokerAccess.class);
	private InstrumentCatalog catalog = mock(InstrumentCatalog.class);
	private InstrumentSearch search = mock(InstrumentSearch.class);
	private QuoteSnapshot quotes = mock(QuoteSnapshot.class);
	private StreamHub streams = mock(StreamHub.class);
	private ExpirySettlements settlements = mock(ExpirySettlements.class);

	private TestFeeds(Broker broker, boolean enabled) {
		when(access.broker()).thenReturn(broker);
		when(access.enabled()).thenReturn(enabled);
	}

	public static TestFeeds zerodha() {
		return new TestFeeds(KiteFeed.BROKER, true);
	}

	public static TestFeeds fyers(boolean enabled) {
		return new TestFeeds(FyersFeed.BROKER, enabled);
	}

	public TestFeeds list(InstrumentCatalog list, InstrumentSearch finder) {
		catalog = list;
		search = finder;
		return this;
	}

	public TestFeeds quotes(QuoteSnapshot own) {
		quotes = own;
		return this;
	}

	public TestFeeds streams(StreamHub own) {
		streams = own;
		return this;
	}

	public TestFeeds settlements(ExpirySettlements own) {
		settlements = own;
		return this;
	}

	public BrokerFeed feed() {
		return new BrokerFeed(access, catalog, search, new QuoteReader(access.broker(), catalog, quotes),
				mock(CandleHistory.class), mock(TickStream.class), streams, mock(Underlyings.class), mock(OptionChainService.class),
				mock(OptionHistory.class), mock(OptionScan.class), mock(MarketScan.class), settlements,
				mock(BrokerFeed.Upkeep.class));
	}

	/** Has the mocked {@code feeds} choose among these as the real ones do; Fyers is off when it is not one of them. */
	public static void answer(BrokerFeeds feeds, BrokerFeed... own) {
		List<BrokerFeed> all = new ArrayList<>(List.of(own));
		if (all.stream().noneMatch(f -> f.broker().equals(FyersFeed.BROKER))) {
			all.add(fyers(false).feed());
		}
		BrokerFeeds real = new BrokerFeeds(all, List.of("ZERODHA", "FYERS"));
		when(feeds.of(any(), anyLong())).thenAnswer(call -> real.of(call.getArgument(0), call.<Long>getArgument(1)));
		when(feeds.of(any())).thenAnswer(call -> real.of(call.getArgument(0)));
	}
}
