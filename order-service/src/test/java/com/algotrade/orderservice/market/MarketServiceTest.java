package com.algotrade.orderservice.market;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.BrokerData;
import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.DayQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuote;
import com.algotrade.orderservice.market.MarketDtos.MarketQuotes;
import com.algotrade.orderservice.paper.PaperPriceBook;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.trading.TradingException;

/** Watchlist and index prices: Kite when it can, the paper book otherwise, never a made-up number. */
class MarketServiceTest {

	static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");

	BrokerData zerodha = mock(BrokerData.class);
	PaperPriceBook paper = new PaperPriceBook(new MutableClock(NOW, ZoneId.of("Asia/Kolkata")));
	MarketService market;

	@BeforeEach
	void setUp() {
		when(zerodha.code()).thenReturn("ZERODHA");
		market = new MarketService(List.of(zerodha), paper);
	}

	@Test
	void kitesPriceComesWithTheDaysChange() {
		when(zerodha.dayQuotes(anyLong(), any())).thenReturn(Map.of("NSE:NIFTY 50",
				new DayQuote("NSE:NIFTY 50", new BigDecimal("25728.55"), new BigDecimal("25660.25"), NOW)));

		MarketQuotes quotes = market.quotes(7, List.of("nse:nifty  50"));

		assertThat(quotes.quotes()).containsExactly(new MarketQuote("NSE:NIFTY 50", new BigDecimal("25728.55"),
				new BigDecimal("25660.25"), new BigDecimal("68.30"), new BigDecimal("0.27"), "ZERODHA", NOW));
		assertThat(quotes.note()).isNull();
	}

	@Test
	void withoutALoginThePaperBookFillsInAndTheScreenIsTold() {
		when(zerodha.dayQuotes(anyLong(), any()))
				.thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today: log in first."));
		paper.update("NSE:INFY", new BigDecimal("1500"));

		MarketQuotes quotes = market.quotes(7, List.of("NSE:INFY,NSE:TCS"));

		assertThat(quotes.loginNeeded()).isTrue();
		assertThat(quotes.note()).contains("log in");
		assertThat(quotes.quotes()).extracting(MarketQuote::instrument, MarketQuote::lastPrice, MarketQuote::source)
				.containsExactly(org.assertj.core.groups.Tuple.tuple("NSE:INFY", new BigDecimal("1500"), "PAPER"),
						org.assertj.core.groups.Tuple.tuple("NSE:TCS", null, null));
	}

	@Test
	void namesAreCheckedAndCounted() {
		assertThatThrownBy(() -> market.quotes(7, List.of("NSE:NIFTY 51")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_INSTRUMENT"));
		assertThatThrownBy(() -> market.quotes(7, List.of("INFY")))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_INSTRUMENT"));
		List<String> many = IntStream.range(0, 61).mapToObj(i -> "NSE:S" + i).toList();
		assertThatThrownBy(() -> market.quotes(7, many))
				.isInstanceOfSatisfying(TradingException.class, e -> assertThat(e.getCode()).isEqualTo("TOO_MANY_INSTRUMENTS"));
		assertThat(market.quotes(7, null).quotes()).isEmpty();
	}

	@Test
	void theIndexStripIsNiftyBankNiftyAndSensexInOneCall() {
		when(zerodha.dayQuotes(anyLong(), any())).thenReturn(Map.of());

		assertThat(market.indices(7).indices()).extracting(i -> i.label())
				.containsExactly("NIFTY 50", "NIFTY BANK", "SENSEX");
		verify(zerodha).dayQuotes(7, new java.util.LinkedHashSet<>(List.of("NSE:NIFTY 50", "NSE:NIFTY BANK", "BSE:SENSEX")));
	}

	@Test
	void withZerodhaOffOnlyPaperPricesShow() {
		MarketService paperOnly = new MarketService(List.of(), paper);
		paper.update("NSE:INFY", new BigDecimal("1500"));

		assertThat(paperOnly.quotes(7, List.of("NSE:INFY")).quotes().getFirst().source()).isEqualTo("PAPER");
	}
}
