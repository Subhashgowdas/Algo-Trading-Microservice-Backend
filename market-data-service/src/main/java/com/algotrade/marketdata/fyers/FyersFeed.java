package com.algotrade.marketdata.fyers;

import java.time.Clock;

import com.algotrade.marketdata.broker.BackgroundWork;
import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.marketdata.feed.BrokerAdapter;
import com.algotrade.marketdata.port.DeepDepth;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.security.brokersession.BrokerSessions;

/** What Fyers brings to its feed (API v3). */
public final class FyersFeed {

	public static final Broker BROKER = new Broker("FYERS", "Fyers", "app.fyers.enabled");

	private FyersFeed() {}

	public static BrokerAdapter adapter(MarketDataProperties properties, BrokerSessions sessions, Clock clock) {
		Fyers settings = properties.fyers();
		BrokerAccess access = new BrokerAccess(BROKER, settings.enabled(), sessions);
		FyersHttp http = new FyersHttp(settings, clock);
		FyersInstruments instruments = new FyersInstruments(http, settings, properties.zone());
		FyersOpenInterest openInterest = new FyersOpenInterest(access, http, instruments, settings.interestFor(),
				BackgroundWork.oneAtATime("fyers-open-interest"), clock);
		return new BrokerAdapter(access, instruments, new FyersCandles(access, http, properties.zone()),
				new FyersQuotes(access, http, clock), new FyersTicker(settings, instruments::indexName, http::plan),
				candles -> openInterest, deepDepth(settings, http), Mode.QUOTE, settings.quotesFor(), settings.overflowEvery(), properties.at(settings.pace()));
	}

	private static DeepDepth deepDepth(Fyers settings, FyersHttp http) {
		return settings.depthLevels() <= 0 ? null
				: new DeepDepth(FyersDepthTicker::gives, settings.depthLevels(), catalog -> new FyersDepthTicker(settings, catalog, http::plan));
	}
}
