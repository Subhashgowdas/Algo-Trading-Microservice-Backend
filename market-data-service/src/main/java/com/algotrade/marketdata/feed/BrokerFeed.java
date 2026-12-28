package com.algotrade.marketdata.feed;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.instruments.InstrumentSearch;
import com.algotrade.marketdata.market.MarketScan;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.OptionHistory;
import com.algotrade.marketdata.options.OptionScan;
import com.algotrade.marketdata.options.Underlyings;
import com.algotrade.marketdata.port.CandleHistory;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.TickStream;
import com.algotrade.marketdata.stream.QuoteReader;
import com.algotrade.marketdata.stream.StreamHub;

/**
 * All market data of one broker. Each broker has a feed of its own, from its instrument list to the streams, and
 * none ever answers with another's data.
 */
public record BrokerFeed(BrokerAccess access, InstrumentCatalog instruments, InstrumentSearch search, QuoteReader quotes,
		CandleHistory candles, TickStream ticker, StreamHub streams, Underlyings underlyings, OptionChainService chains,
		OptionHistory chainHistory, OptionScan optionScan, MarketScan marketScan, ExpirySettlements settlements,
		Upkeep upkeep) {

	/** What keeps a feed going; {@link FeedSchedule} runs it. */
	public interface Upkeep {
		/** Loads a public instrument list that is missing or old. */
		void prepare();

		/** Brings the price sockets in line with what is watched. */
		void connect();

		/** Drops what is of an earlier day. */
		void tidy();

		void stop();
	}

	public Broker broker() {
		return access.broker();
	}
}
