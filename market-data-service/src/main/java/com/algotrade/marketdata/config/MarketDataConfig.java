package com.algotrade.marketdata.config;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.algotrade.marketdata.api.StreamHub;
import com.algotrade.marketdata.candles.CandleStore;
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.LiveCandles;
import com.algotrade.marketdata.candles.Sessions;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.RateGate;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.PreviousOi;
import com.algotrade.marketdata.ticker.KiteTicker;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerServiceProperties;
import com.algotrade.security.brokersession.BrokerServiceSessions;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * The service's parts. With {@code app.kite.enabled=false} no session is ever read (every answer
 * says Zerodha data is off) and INTERNAL_API_KEY is not needed.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BrokerServiceProperties.class)
public class MarketDataConfig {

	/** A historical read waits at most this long for Kite's 3-a-second slot. */
	static final Duration HISTORY_WAIT = Duration.ofSeconds(10);
	/** A quote read waits at most this long for Kite's 1-a-second slot. */
	static final Duration QUOTE_WAIT = Duration.ofSeconds(5);

	@Bean
	BrokerSessions kiteSessions(MarketDataProperties properties, BrokerServiceProperties brokerService, Clock clock) {
		return properties.kite().enabled() ? new BrokerServiceSessions(KiteAccess.BROKER, brokerService, clock) : userId -> Optional.empty();
	}

	@Bean
	KiteAccess kiteAccess(MarketDataProperties properties, BrokerSessions sessions) {
		return new KiteAccess(properties.kite().enabled(), sessions);
	}

	@Bean
	KiteHttp kiteHttp(MarketDataProperties properties) {
		return new KiteHttp(properties.kite());
	}

	@Bean
	InstrumentIndex instrumentIndex(KiteAccess kite, KiteHttp http, MarketDataProperties properties, Clock clock) {
		return new InstrumentIndex(kite, http, properties.instruments(), clock);
	}

	@Bean
	TickBook tickBook() {
		return new TickBook();
	}

	@Bean
	Subscriptions subscriptions(MarketDataProperties properties, Clock clock) {
		return new Subscriptions(properties.stream().linger(), clock);
	}

	@Bean
	LiveCandles liveCandles(MarketDataProperties properties, InstrumentIndex index, Clock clock) {
		return new LiveCandles(new Sessions(properties.history().sessionOpen(), properties.zone()),
				token -> index.byToken(token).map(Instrument::exchange).orElse(null), clock);
	}

	@Bean
	KiteTicker kiteTicker(KiteAccess kite, Subscriptions subscriptions, TickBook book, LiveCandles live,
			MarketDataProperties properties, Clock clock) {
		return new KiteTicker(kite, subscriptions, book, List.of(live), properties.kite().wsUrl(),
				properties.kite().maxTokensPerSocket(), properties.stream().silentFor(), clock, KiteTicker.jdkConnector());
	}

	@Bean
	Quotes quotes(KiteAccess kite, KiteHttp http, TickBook book, KiteTicker ticker, Subscriptions subscriptions,
			MarketDataProperties properties, Clock clock) {
		return new Quotes(kite, http, book, ticker, subscriptions,
				new RateGate(properties.kite().quotesPerSecond(), QUOTE_WAIT), clock);
	}

	@Bean
	CandleStore candleStore(JdbcTemplate jdbc, MarketDataProperties properties) {
		return new CandleStore(jdbc, properties.zone());
	}

	@Bean
	HistoricalService historicalService(KiteAccess kite, KiteHttp http, InstrumentIndex index, CandleStore store,
			LiveCandles live, TickBook book, Subscriptions subscriptions, MarketDataProperties properties, Clock clock) {
		return new HistoricalService(kite, http, index, store, live, book, subscriptions,
				new RateGate(properties.kite().historicalPerSecond(), HISTORY_WAIT), properties.history(), clock);
	}

	/** One reader at a time, on a virtual thread: the historical API allows 3 requests a second per key. */
	@Bean(destroyMethod = "")
	PreviousOi previousOi(HistoricalService history, Clock clock) {
		return new PreviousOi(history,
				java.util.concurrent.Executors.newSingleThreadExecutor(Thread.ofVirtual().name("previous-oi").factory()),
				clock);
	}

	@Bean
	OptionChainService optionChainService(InstrumentIndex index, Quotes quotes, MarketDataProperties properties,
			Clock clock, PreviousOi previousOi) {
		return new OptionChainService(index, quotes, properties.options(), clock, previousOi);
	}

	@Bean
	ExpirySettlements expirySettlements(HistoricalService history, MarketDataProperties properties, Clock clock) {
		return new ExpirySettlements(history, properties.options(), clock);
	}

	@Bean
	StreamHub streamHub(Quotes quotes, TickBook book, KiteTicker ticker, Subscriptions subscriptions,
			OptionChainService chains, LiveCandles live, MarketDataProperties properties, Clock clock) {
		return new StreamHub(quotes, book, ticker, subscriptions, chains, live, properties.stream(), clock);
	}
}
