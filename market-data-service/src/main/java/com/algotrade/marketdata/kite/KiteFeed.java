package com.algotrade.marketdata.kite;

import java.time.Clock;
import java.time.Duration;

import com.algotrade.marketdata.broker.BackgroundWork;
import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.RequestBudget;
import com.algotrade.marketdata.broker.RequestBudget.Limits;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.config.MarketDataProperties.Kite;
import com.algotrade.marketdata.feed.BrokerAdapter;
import com.algotrade.marketdata.options.PreviousOi;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.security.brokersession.BrokerSessions;

/** What Zerodha brings to its feed (Kite Connect v3). */
public final class KiteFeed {

	public static final Broker BROKER = new Broker("ZERODHA", "Zerodha", "app.kite.enabled");

	/** A historical read waits at most this long for its turn, */
	private static final Duration HISTORY_WAIT = Duration.ofSeconds(10);
	/** and a quote read this long. */
	private static final Duration QUOTE_WAIT = Duration.ofSeconds(5);
	/** Prices beyond the 3000 of a socket: one quote request reads 500. */
	private static final Duration OVERFLOW_EVERY = Duration.ofSeconds(2);

	private KiteFeed() {}

	public static BrokerAdapter adapter(MarketDataProperties properties, BrokerSessions sessions, Clock clock) {
		Kite settings = properties.kite();
		BrokerAccess access = new BrokerAccess(BROKER, settings.enabled(), sessions);
		KiteHttp http = new KiteHttp(settings);
		return new BrokerAdapter(access, new KiteInstruments(access, http),
				new KiteCandles(access, http, new RequestBudget("Kite", HISTORY_WAIT, 1, clock),
						Limits.perSecond(settings.historicalPerSecond())),
				new KiteQuotes(access, http, new RequestBudget("Kite", QUOTE_WAIT, 1, clock),
						Limits.perSecond(settings.quotesPerSecond()), clock),
				new KiteTicker(settings.wsUrl(), settings.maxTokensPerSocket(), settings.silentFor()),
				candles -> new PreviousOi(candles, BackgroundWork.oneAtATime("zerodha-previous-oi"), clock), null, Mode.FULL,
				Duration.ZERO, OVERFLOW_EVERY, properties);
	}
}
