package com.algotrade.orderservice.paper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.DayQuote;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.BrokerPrices;
import com.algotrade.orderservice.discipline.EntryType;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.orderservice.trading.PlanStatus;
import com.algotrade.orderservice.trading.TradingHarness;

/**
 * Paper fills on live prices, each trader's read with their own login, and typed prices only as the
 * marked fallback.
 */
class PaperPriceFeedTest {

	static final long OTHER = 8;

	final TradingHarness h = new TradingHarness();
	final BrokerPrices zerodha = mock(BrokerPrices.class);
	PaperPrices prices;
	PaperPriceFeed feed;

	@BeforeEach
	void setUp() {
		prices = new PaperPrices(this::feed, h.prices,
				new PaperProperties(new BigDecimal("1000000"), "zerodha", null), h.clock);
		feed = new PaperPriceFeed(h.paper, prices);
	}

	Optional<BrokerPrices> feed(String code) {
		return "ZERODHA".equals(code) ? Optional.of(zerodha) : Optional.empty();
	}

	void live(long userId, String last) {
		when(zerodha.dayQuotes(eq(userId), any())).thenReturn(Map.of("NSE:INFY",
				new DayQuote("NSE:INFY", new BigDecimal(last), new BigDecimal("1000"), h.clock.instant())));
	}

	void loggedOut(long userId) {
		when(zerodha.dayQuotes(eq(userId), any()))
				.thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN, "Not logged in to Zerodha today."));
	}

	@Test
	void aWaitingPaperOrderFillsOnTheLivePriceOfItsOwnTrader() {
		long id = h.submit("PAPER", Side.LONG, EntryType.LIMIT, "1000", "990", "1030", 10, null);
		SendResult other = h.paper.place(new OrderRequest(OTHER, "OTHER-1", "NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 5,
				new BigDecimal("1000"), null));
		assertThat(other).isInstanceOf(SendResult.Accepted.class);
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY); // no price yet

		live(TradingHarness.USER, "1005");
		loggedOut(OTHER);
		feed.tick();
		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY); // 1005 does not reach a 1000 buy

		live(TradingHarness.USER, "999.50");
		feed.tick();

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.OPEN);
		assertThat(h.plan(id).getEntryFillPrice()).isEqualByComparingTo("1000"); // a limit buy fills at its limit
		// the other trader is not logged in: user 7's price never fills their order
		assertThat(h.paperBook).filteredOn(o -> o.getUserId() == OTHER)
				.extracting(PaperOrder::getStatus).containsExactly(PaperOrder.Status.OPEN);
		assertThat(h.prices.price(OTHER, "NSE:INFY")).isEmpty();
		assertThat(h.prices.price(TradingHarness.USER, "NSE:INFY")).get()
				.extracting(PaperPriceBook.PaperPrice::source).isEqualTo("ZERODHA");
	}

	@Test
	void withoutALoginTheTraderIsToldAndATypedPriceStandsInMarked() {
		loggedOut(TradingHarness.USER);
		h.prices.typed(TradingHarness.USER, "NSE:INFY", new BigDecimal("1000"));

		PaperPrices.Read read = prices.read(TradingHarness.USER, List.of("NSE:INFY"));

		assertThat(read.loginNeeded()).isTrue();
		assertThat(read.note()).contains("log in to Zerodha");
		assertThat(read.live()).isEmpty();
		assertThat(read.prices().get("NSE:INFY").typed()).isTrue();
		assertThat(prices.liveNow(TradingHarness.USER, "NSE:INFY")).isEmpty(); // typing is allowed
	}

	@Test
	void aLivePriceShutsOutTypedOnesForAWhile() {
		live(TradingHarness.USER, "1005");
		prices.read(TradingHarness.USER, List.of("NSE:INFY"));

		assertThat(prices.liveNow(TradingHarness.USER, "NSE:INFY")).isPresent();
		assertThat(prices.liveNow(OTHER, "NSE:INFY")).isEmpty(); // another trader's feed is their own

		h.clock.advance(PaperPrices.LIVE_FOR.plus(Duration.ofSeconds(1)));
		assertThat(prices.liveNow(TradingHarness.USER, "NSE:INFY")).isEmpty(); // the feed went quiet: typing is allowed
	}

	@Test
	void typedPricesAreEachTradersOwn() {
		h.prices.typed(OTHER, "NSE:INFY", new BigDecimal("1"));
		long id = h.submit("PAPER", Side.LONG, EntryType.LIMIT, "1000", "990", "1030", 10, null);

		h.paper.onPrice(OTHER, "NSE:INFY", new BigDecimal("1"));

		assertThat(h.plan(id).getStatus()).isEqualTo(PlanStatus.PENDING_ENTRY);
		assertThat(h.prices.all(TradingHarness.USER)).isEmpty();
	}

	@Test
	void theBrokerTheTraderIsLoggedInToGivesThePrices() {
		BrokerPrices fyers = mock(BrokerPrices.class);
		when(fyers.dayQuotes(eq(TradingHarness.USER), any())).thenReturn(Map.of("NSE:INFY",
				new DayQuote("NSE:INFY", new BigDecimal("1005"), new BigDecimal("1000"), h.clock.instant())));
		when(fyers.dayQuotes(eq(OTHER), any())).thenThrow(new BrokerDataException(Reason.NOT_LOGGED_IN, "no Fyers"));
		loggedOut(TradingHarness.USER);
		loggedOut(OTHER);
		PaperPrices both = new PaperPrices(code -> "FYERS".equals(code) ? Optional.of(fyers) : feed(code), h.prices,
				new PaperProperties(new BigDecimal("1000000"), "ZERODHA, fyers", null), h.clock);

		PaperPrices.Read read = both.read(TradingHarness.USER, List.of("NSE:INFY"));
		assertThat(read.prices().get("NSE:INFY").source()).isEqualTo("FYERS");
		assertThat(read.loginNeeded()).isFalse();

		PaperPrices.Read none = both.read(OTHER, List.of("NSE:INFY"));
		assertThat(none.loginNeeded()).isTrue();
		assertThat(none.note()).contains("Zerodha or Fyers");
	}

	@Test
	void noFeedSetMeansTypedPricesOnly() {
		PaperPrices none = new PaperPrices(this::feed, h.prices, new PaperProperties(new BigDecimal("1"), null, null),
				h.clock);

		assertThat(none.hasFeed()).isFalse();
		assertThat(none.read(TradingHarness.USER, List.of("NSE:INFY")).note()).contains("no live price feed");
	}
}
