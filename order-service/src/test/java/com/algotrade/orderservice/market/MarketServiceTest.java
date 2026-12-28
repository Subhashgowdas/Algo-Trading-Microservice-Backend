package com.algotrade.orderservice.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.paper.PaperPrices;
import com.algotrade.orderservice.paper.PaperProperties;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.trading.TradingException;

/**
 * Watchlist and index prices per account: a live broker shows its own prices only; paper shows the
 * paper feed's live prices, else the trader's typed ones (marked). Never a made-up number.
 */
class MarketServiceTest {

	static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");
	static final MutableClock CLOCK = new MutableClock(NOW, ZoneId.of("Asia/Kolkata"));

	static final PaperProperties PAPER = new PaperProperties(new BigDecimal("1000000"), "ZERODHA", null);

	BrokerPrices zerodha = mock(BrokerPrices.class);
	PaperPriceBook book = new PaperPriceBook(CLOCK);
	MarketService market;

	@BeforeEach
	void setUp() {
		when(zerodha.read(anyLong(), any())).thenCallRealMethod(); // the port's own read over these day quotes
		market = new MarketService(TestBrokers.registry(TestBrokers.live("ZERODHA", zerodha),
				TestBrokers.paper(PAPER, paperPrices(zerodha))), new MarketProperties(60));
	}

	/** Paper priced by this feed for Zerodha; null: Zerodha is switched off here. */
	PaperPrices paperPrices(BrokerPrices feed) {
		return new PaperPrices(code -> "ZERODHA".equals(code) ? Optional.ofNullable(feed) : Optional.empty(), book, PAPER,
				CLOCK);
	}

	@Test
	void kitesPriceComesWithTheDaysChange() {
		when(zerodha.dayQuotes(anyLong(), any())).thenReturn(Map.of("NSE:NIFTY 50",
				new DayQuote("NSE:NIFTY 50", new BigDecimal("25728.55"), new BigDecimal("25660.25"), NOW)));

		MarketQuotes quotes = market.quotes(7, "ZERODHA", List.of("nse:nifty  50"));

		assertThat(quotes.quotes()).containsExactly(new MarketQuote("NSE:NIFTY 50", new BigDecimal("25728.55"),
				new BigDecimal("25660.25"), new BigDecimal("68.30"), new BigDecimal("0.27"), "ZERODHA", NOW));
		assertThat(quotes.note()).isNull();
		assertThat(quotes.broker()).isEqualTo("ZERODHA");
	}

	@Test
	void aLiveBrokerWithoutALoginShowsNoPriceNeverAPaperOne() {
		when(zerodha.dayQuotes(anyLong(), any()))
				.thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first."));
		book.typed(7, "NSE:INFY", new BigDecimal("1500"));

		MarketQuotes quotes = market.quotes(7, "ZERODHA", List.of("NSE:INFY,NSE:TCS"));

		assertThat(quotes.loginNeeded()).isTrue();
		assertThat(quotes.note()).contains("log in");
		assertThat(quotes.quotes()).extracting(MarketQuote::instrument, MarketQuote::lastPrice, MarketQuote::source)
				.containsExactly(tuple("NSE:INFY", null, null), tuple("NSE:TCS", null, null));
	}

	@Test
	void paperShowsTheFeedsLivePricesReadWithTheTradersOwnLogin() {
		when(zerodha.dayQuotes(7L, new java.util.LinkedHashSet<>(List.of("NSE:INFY")))).thenReturn(Map.of("NSE:INFY",
				new DayQuote("NSE:INFY", new BigDecimal("1510"), new BigDecimal("1500"), NOW)));

		MarketQuotes quotes = market.quotes(7, "PAPER", List.of("NSE:INFY"));

		assertThat(quotes.broker()).isEqualTo("PAPER");
		assertThat(quotes.quotes().getFirst()).isEqualTo(new MarketQuote("NSE:INFY", new BigDecimal("1510"),
				new BigDecimal("1500"), new BigDecimal("10"), new BigDecimal("0.67"), "ZERODHA", NOW));
		assertThat(book.price(7, "NSE:INFY")).get().extracting(p -> p.source()).isEqualTo("ZERODHA");
		assertThat(book.price(8, "NSE:INFY")).isEmpty(); // another trader's paper is not priced by this login
	}

	@Test
	void paperWithoutALoginAsksForOneAndShowsTypedPricesMarked() {
		when(zerodha.dayQuotes(anyLong(), any()))
				.thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first."));
		book.typed(7, "NSE:INFY", new BigDecimal("1500"));
		book.typed(8, "NSE:TCS", new BigDecimal("4000")); // another trader's typed price

		MarketQuotes quotes = market.quotes(7, "PAPER", List.of("NSE:INFY,NSE:TCS"));

		assertThat(quotes.loginNeeded()).isTrue();
		assertThat(quotes.note()).contains("log in to Zerodha");
		assertThat(quotes.quotes()).extracting(MarketQuote::instrument, MarketQuote::lastPrice, MarketQuote::source)
				.containsExactly(tuple("NSE:INFY", new BigDecimal("1500"), "TYPED"), tuple("NSE:TCS", null, null));
	}

	@Test
	void aBrokerNotSwitchedOnIsRefused() {
		assertThatThrownBy(() -> market.quotes(7, "FYERS", List.of("NSE:INFY")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("BROKER_NOT_AVAILABLE"));
		verify(zerodha, never()).dayQuotes(anyLong(), any());
	}

	@Test
	void namesAreCheckedAndCounted() {
		assertThatThrownBy(() -> market.quotes(7, "ZERODHA", List.of("NSE:NIFTY <50>")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_INSTRUMENT"));
		assertThatThrownBy(() -> market.quotes(7, "ZERODHA", List.of("INFY")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_INSTRUMENT"));
		List<String> many = IntStream.range(0, 61).mapToObj(i -> "NSE:S" + i).toList();
		assertThatThrownBy(() -> market.quotes(7, "ZERODHA", many))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("TOO_MANY_INSTRUMENTS"));
		assertThat(market.quotes(7, "ZERODHA", null).quotes()).isEmpty();
	}

	@Test
	void theIndexStripIsNiftyBankNiftyAndSensexInOneCall() {
		when(zerodha.dayQuotes(anyLong(), any())).thenReturn(Map.of());

		assertThat(market.indices(7, "ZERODHA").indices()).extracting(i -> i.label())
				.containsExactly("NIFTY 50", "NIFTY BANK", "SENSEX");
		verify(zerodha).dayQuotes(7, new java.util.LinkedHashSet<>(List.of("NSE:NIFTY 50", "NSE:NIFTY BANK", "BSE:SENSEX")));
	}

	@Test
	void withTheFeedOffPaperHasTypedPricesOnly() {
		MarketService paperOnly = new MarketService(TestBrokers.registry(TestBrokers.paper(PAPER, paperPrices(null))), new MarketProperties(60));
		book.typed(7, "NSE:INFY", new BigDecimal("1500"));

		MarketQuotes quotes = paperOnly.quotes(7, "PAPER", List.of("NSE:INFY"));

		assertThat(quotes.quotes().getFirst().source()).isEqualTo("TYPED");
		assertThat(quotes.note()).contains("switched off");
		assertThat(quotes.loginNeeded()).isFalse();
	}
}
