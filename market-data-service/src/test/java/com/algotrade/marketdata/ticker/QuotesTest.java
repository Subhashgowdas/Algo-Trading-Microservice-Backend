package com.algotrade.marketdata.ticker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.RequestBudget;
import com.algotrade.marketdata.broker.RequestBudget.Limits;
import com.algotrade.marketdata.instruments.Csv;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.kite.KiteFeed;
import com.algotrade.marketdata.kite.KiteHttp;
import com.algotrade.marketdata.kite.KiteQuotes;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.marketdata.ticks.TickBook;
import com.algotrade.security.brokersession.BrokerSession;

/** Reads come from the stream when it is live, else from Kite's quote API, and are streamed after. */
class QuotesTest {

	static final String QUOTE = """
			{"NSE:INFY":{"instrument_token":408065,"timestamp":"2026-12-23 10:00:01","last_trade_time":"2026-12-23 10:00:00",
			 "last_price":1523.45,"last_quantity":5,"buy_quantity":100,"sell_quantity":200,"volume":123456,
			 "average_price":1520.1,"oi":0,"oi_day_high":0,"oi_day_low":0,"net_change":0,
			 "ohlc":{"open":1510,"high":1530,"low":1505,"close":1500},
			 "depth":{"buy":[{"price":1523.4,"quantity":10,"orders":2}],"sell":[{"price":1523.5,"quantity":7,"orders":1}]}}}
			""";

	final TestClock clock = new TestClock("2026-12-23T10:00:05");
	final TickBook book = new TickBook();
	final Subscriptions subs = new Subscriptions(Duration.ofSeconds(30), clock);
	final Ticker ticker = mock(Ticker.class);
	final KiteHttp http = mock(KiteHttp.class);
	final Quotes quotes = new Quotes(access(true, new BrokerSession("k", "t")),
			source(access(true, new BrokerSession("k", "t"))), book, ticker,
			subs, Duration.ZERO, clock);
	final Instrument infy = Csv.snapshot().byName().get("NSE:INFY");

	@Test
	void withoutALiveStreamKitesQuoteIsReadAndKept() {
		when(http.quote(any(), anyList())).thenReturn(JsonMapper.builder().build().readTree(QUOTE));
		Map<Long, Tick> read = quotes.read(1, List.of(infy), Mode.QUOTE);
		Tick t = read.get(408065L);
		assertThat(t.lastPrice()).isEqualByComparingTo("1523.45");
		assertThat(t.close()).isEqualByComparingTo("1500");
		assertThat(t.volume()).isEqualTo(123456);
		assertThat(t.bestBid().price()).isEqualByComparingTo("1523.4");
		assertThat(t.bestAsk().quantity()).isEqualTo(7);
		assertThat(t.exchangeTime()).isEqualTo(TestClock.ist("2026-12-23T10:00:01"));
		assertThat(t.source()).isEqualTo(Tick.REST);
		assertThat(book.get(408065)).isPresent();
		assertThat(subs.desired().get(1L)).containsEntry(408065L, Mode.QUOTE); // streamed from now on
	}

	@Test
	void aLiveStreamIsReadWithoutAskingKite() {
		book.put(new Tick(408065, new java.math.BigDecimal("1600"), null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null, null, Mode.QUOTE, Tick.STREAM, clock.instant()));
		when(ticker.isLive(eq(408065L), any())).thenReturn(true);
		assertThat(quotes.read(1, List.of(infy), Mode.QUOTE).get(408065L).lastPrice()).isEqualByComparingTo("1600");
		verify(http, never()).quote(any(), anyList());
	}

	@Test
	void aPriceIsCurrentWhileItsStreamIsLiveAndElseOfWhenItWasRead() {
		Tick streamed = new Tick(408065, new java.math.BigDecimal("1600"), null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null, null, Mode.QUOTE, Tick.STREAM, clock.instant().minusSeconds(900));
		when(ticker.currentAt(408065L)).thenReturn(Optional.of(clock.instant()));
		assertThat(quotes.asOf(streamed)).isEqualTo(clock.instant());

		when(ticker.currentAt(408065L)).thenReturn(Optional.empty());
		assertThat(quotes.asOf(streamed)).isEqualTo(clock.instant().minusSeconds(900));
	}

	@Test
	void aStreamInALighterModeThanAskedIsNotEnough() {
		book.put(new Tick(408065, new java.math.BigDecimal("1600"), null, null, null, null, null, null, null, null, null,
				null, null, null, null, null, null, null, Mode.LTP, Tick.STREAM, clock.instant()));
		when(ticker.isLive(eq(408065L), any())).thenReturn(true);
		when(http.quote(any(), anyList())).thenReturn(JsonMapper.builder().build().readTree(QUOTE));
		quotes.read(1, List.of(infy), Mode.FULL);
		verify(http).quote(any(), anyList());
	}

	@Test
	void withoutALoginNothingIsRead() {
		Quotes none = new Quotes(access(true, null), source(access(true, null)), book, ticker, subs,
				Duration.ZERO, clock);
		assertThatThrownBy(() -> none.read(1, List.of(infy), Mode.QUOTE)).isInstanceOf(MarketDataException.class)
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(MarketDataException.Reason.NOT_LOGGED_IN);
		Quotes off = new Quotes(access(false, null), source(access(false, null)), book, ticker, subs,
				Duration.ZERO, clock);
		assertThatThrownBy(() -> off.read(1, List.of(infy), Mode.QUOTE))
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(MarketDataException.Reason.OFF);
	}

	private static BrokerAccess access(boolean on, BrokerSession session) {
		return new BrokerAccess(KiteFeed.BROKER, on, u -> Optional.ofNullable(session));
	}

	private KiteQuotes source(BrokerAccess access) {
		return new KiteQuotes(access, http, new RequestBudget("Kite", Duration.ofSeconds(1), 1, clock), Limits.perSecond(10), clock);
	}
}
