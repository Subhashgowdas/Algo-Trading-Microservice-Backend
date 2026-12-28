package com.algotrade.marketdata.feed;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;

import com.algotrade.marketdata.broker.BackgroundWork;
import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.candles.CandleCheck;
import com.algotrade.marketdata.candles.CandleStore;
import com.algotrade.marketdata.candles.DailyFigures;
import com.algotrade.marketdata.candles.HistoricalService;
import com.algotrade.marketdata.candles.LiveCandles;
import com.algotrade.marketdata.candles.Sessions;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.config.MarketDataProperties.History;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.InstrumentIndex;
import com.algotrade.marketdata.instruments.InstrumentSearch;
import com.algotrade.marketdata.market.MarketScan;
import com.algotrade.marketdata.market.YearFigures;
import com.algotrade.marketdata.options.ExpirySettlements;
import com.algotrade.marketdata.options.IvDays;
import com.algotrade.marketdata.options.OptionChainService;
import com.algotrade.marketdata.options.OptionHistory;
import com.algotrade.marketdata.options.OptionScan;
import com.algotrade.marketdata.options.Underlyings;
import com.algotrade.marketdata.port.OpenInterest;
import com.algotrade.marketdata.reference.ReferenceIndex;
import com.algotrade.marketdata.stream.QuoteReader;
import com.algotrade.marketdata.stream.StreamHub;
import com.algotrade.marketdata.ticker.OrderBooks;
import com.algotrade.marketdata.ticker.OverflowReader;
import com.algotrade.marketdata.ticker.Quotes;
import com.algotrade.marketdata.ticker.Subscriptions;
import com.algotrade.marketdata.ticker.Ticker;
import com.algotrade.marketdata.ticks.TickBook;

/** Builds a broker's feed from what the broker brings ({@link BrokerAdapter}). */
public final class FeedAssembler {

	private final ReferenceIndex reference;
	private final JdbcTemplate jdbc;
	private final Clock clock;

	public FeedAssembler(ReferenceIndex reference, JdbcTemplate jdbc, Clock clock) {
		this.reference = reference;
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public BrokerFeed assemble(BrokerAdapter broker) {
		Broker who = broker.access().broker();
		MarketDataProperties settings = broker.settings();
		Sessions sessions = sessions(settings);

		InstrumentIndex index = new InstrumentIndex(broker.access(), broker.instruments(), settings.instruments(), clock);
		TickBook book = new TickBook();
		Subscriptions subscriptions = new Subscriptions(settings.stream().linger(), clock);
		LiveCandles live = new LiveCandles(sessions, token -> index.byToken(token).map(Instrument::exchange).orElse(null), clock);
		Ticker ticker = new Ticker(broker.access(), broker.ticker(), subscriptions, book, List.of(live), clock,
				Ticker.jdkConnector());
		OrderBooks orderBooks = OrderBooks.of(broker.deepDepth(), broker.access(), index, clock, Ticker.jdkConnector());
		OverflowReader overflow = new OverflowReader(ticker, broker.quotes(), index, sessions, book, broker.overflowEvery(),
				background(who, "overflow"), clock);
		Quotes quotes = new Quotes(broker.access(), broker.quotes(), book, ticker, subscriptions, broker.quotesFor(), clock);
		HistoricalService candles = new HistoricalService(who, broker.candles(), index,
				new CandleStore(jdbc, settings.history(), clock), new CandleCheck(sessions), live, book, subscriptions,
				settings.history(), clock);

		OpenInterest openInterest = broker.openInterest().apply(candles);
		Underlyings underlyings = new Underlyings(index, settings.options());
		OptionChainService chains = new OptionChainService(who, index, quotes, settings.options(), broker.legMode(), clock,
				openInterest);
		OptionHistory chainHistory = new OptionHistory(candles, settings.options(), background(who, "option-history"), clock);
		OptionScan optionScan = new OptionScan(index, underlyings, quotes, openInterest, new IvDays(who, jdbc),
				settings.options(), () -> subscriptions.desired().keySet(), clock);
		DailyFigures<YearFigures> year = new DailyFigures<>(candles, YearFigures.DAYS,
				days -> YearFigures.of(days, settings.market().averageDays()), background(who, "year-figures"), clock);
		StreamHub streams = new StreamHub(quotes, book, orderBooks, ticker, subscriptions, chains, live, settings.stream(), clock);

		return new BrokerFeed(broker.access(), index, new InstrumentSearch(index, reference, clock),
				new QuoteReader(who, index, quotes), candles, ticker, streams, underlyings, chains, chainHistory, optionScan,
				new MarketScan(index, reference, quotes, year, settings.market(), clock),
				new ExpirySettlements(who, candles, settings.options(), clock), new BrokerFeed.Upkeep() {

					@Override
					public void prepare() {
						index.prepare();
					}

					@Override
					public void connect() {
						ticker.tick();
						overflow.tick();
						orderBooks.tick();
					}

					@Override
					public void tidy() {
						live.evictOldDays();
					}

					@Override
					public void stop() {
						streams.stop();
						ticker.stop();
						orderBooks.stop();
					}
				});
	}

	private static Executor background(Broker who, String what) {
		return BackgroundWork.oneAtATime(who.code().toLowerCase(Locale.ROOT) + "-" + what);
	}

	static Sessions sessions(MarketDataProperties settings) {
		History h = settings.history();
		Map<LocalDate, Sessions.Hours> special = h.specialSessions().stream()
				.collect(Collectors.toMap(History.SpecialSession::day, s -> new Sessions.Hours(s.open(), s.close())));
		return new Sessions(h.sessionOpen(), h.sessionClose(), special, settings.zone());
	}
}
