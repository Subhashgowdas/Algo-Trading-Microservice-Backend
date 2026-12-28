package com.algotrade.marketdata.fyers;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.marketdata.TestClock;
import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.marketdata.config.TestSettings;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.options.OptionChainService.Window;
import com.algotrade.marketdata.port.InstrumentSource;
import com.algotrade.marketdata.ticks.Tick;
import com.algotrade.security.brokersession.BrokerSession;

/** Fyers's REST API and symbol lists: what is asked, what is read, and what a refusal means. The rows are real ones. */
class FyersApiTest {

	static final LocalDate EXPIRY = LocalDate.of(2026, 12, 29);

	static final String NSE_CM = """
			{"NSE:SBIN-EQ":{"fyToken":"10100000003045","exSymbol":"SBIN","exSymName":"STATE BANK OF INDIA","exSeries":"EQ","exInstType":0,
			  "underSym":"SBIN","expiryDate":"","optType":"XX","strikePrice":-1,"minLotSize":1,"tickSize":0.1,"previousOi":0},
			 "NSE:NIFTY50-INDEX":{"fyToken":"101000000026000","exSymbol":"NIFTY","exSymName":"NIFTY","exSeries":"XX","exInstType":10,
			  "underSym":"NIFTY","expiryDate":"","optType":"XX","strikePrice":-1,"minLotSize":0,"tickSize":0.05,"previousOi":0},
			 "NSE:SGBAPR28I-GB":{"fyToken":"101000000018862","exSymbol":"SGBAPR28I","exSymName":"2.50%GOLDBONDS2028SR-I","exSeries":"GB","exInstType":2,
			  "underSym":"SGBAPR28I","expiryDate":"","optType":"XX","strikePrice":-1,"minLotSize":1,"tickSize":0.01,"previousOi":0},
			 "NSE:BROKEN-EQ":{"fyToken":"","exSymbol":"BROKEN"}}""";
	static final String BSE_CM = """
			{"BSE:SBIN-A":{"fyToken":"1210000000500112","exSymbol":"SBIN","exSymName":"STATE BANK OF INDIA","exSeries":"A","exInstType":0,
			  "underSym":"SBIN","expiryDate":"","optType":"XX","strikePrice":-1,"minLotSize":1,"tickSize":0.05,"previousOi":0},
			 "BSE:METAL-INDEX":{"fyToken":"121000000014","exSymbol":"METAL","exSymName":"S&P BSE METAL-INDEX","exSeries":"XX","exInstType":10,
			  "underSym":"Metal","expiryDate":"","optType":"XX","strikePrice":-1,"minLotSize":1,"tickSize":0.01,"previousOi":0}}""";
	static final String NSE_FO = """
			{"NSE:NIFTY26DECFUT":{"fyToken":"101126122958875","exSymbol":"NIFTY","exSymName":"NIFTY26DECFUT","exSeries":"XX","exInstType":11,
			  "underSym":"NIFTY","expiryDate":"1798538400","optType":"XX","strikePrice":-1,"minLotSize":65,"tickSize":0.1,"previousOi":8544700},
			 "NSE:NIFTY26DEC17350CE":{"fyToken":"101126122935068","exSymbol":"NIFTY","exSymName":"NIFTY26DEC17350CE","exSeries":"XX","exInstType":14,
			  "underSym":"NIFTY","expiryDate":"1798538400","optType":"CE","strikePrice":17350,"minLotSize":65,"tickSize":0.05,"previousOi":0}}""";

	final TestClock clock = new TestClock("2026-12-23T10:00:05");
	final BrokerAccess access = new BrokerAccess(FyersFeed.BROKER, true, u -> Optional.of(new BrokerSession("APP-100", "tok")));
	WireMockServer fyers;
	Fyers settings;
	FyersHttp http;
	FyersInstruments instruments;
	Map<String, Instrument> listed;

	@BeforeEach
	void start() {
		fyers = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		fyers.start();
		settings = TestSettings.with(Map.of("app.fyers.api-url", fyers.baseUrl() + "/api/v3", "app.fyers.data-url", fyers.baseUrl() + "/data",
				"app.fyers.symbols-url", fyers.baseUrl() + "/sym", "app.fyers.lists", "NSE_CM,BSE_CM,NSE_FO")).fyers();
		http = new FyersHttp(settings, clock);
		answer("/api/v3/profile", 200, "{\"s\":\"ok\",\"code\":200,\"data\":{\"fy_id\":\"XX1\",\"is_prime\":false}}");
		answer("/sym/index_hsm_mapping.json", 200, "{\"NSE:NIFTY50-INDEX\":\"Nifty 50\"}");
		answer("/sym/NSE_CM_sym_master.json", 200, NSE_CM);
		answer("/sym/BSE_CM_sym_master.json", 200, BSE_CM);
		answer("/sym/NSE_FO_sym_master.json", 200, NSE_FO);
		instruments = new FyersInstruments(http, settings, TestClock.IST);
	}

	@AfterEach
	void stop() {
		fyers.stop();
	}

	private void answer(String path, int status, String body) {
		fyers.stubFor(get(urlPathEqualTo(path)).willReturn(aResponse().withStatus(status).withBody(body)));
	}

	private Instrument instrument(String name) {
		if (listed == null) {
			listed = instruments.load(7).rows().stream().collect(java.util.stream.Collectors.toMap(Instrument::instrument, i -> i));
		}
		return listed.get(name);
	}

	// ---------------------------------------------------------------- symbol lists

	@Test
	void everyInstrumentHasTheNameItHasWithEveryBrokerAndKeepsFyersOwn() {
		InstrumentSource.Rows read = instruments.load(7);
		assertThat(read.skipped()).isEqualTo(1);
		assertThat(read.rows()).extracting(Instrument::instrument).containsExactlyInAnyOrder("NSE:SBIN", "NSE:NIFTY 50", "NSE:SGBAPR28I-GB",
				"BSE:SBIN", "BSE:METAL INDEX", "NFO:NIFTY26DECFUT", "NFO:NIFTY26DEC17350CE");
		Instrument call = instrument("NFO:NIFTY26DEC17350CE");
		assertThat(call.brokerSymbol()).isEqualTo("NSE:NIFTY26DEC17350CE");
		assertThat(call.expiry()).isEqualTo(EXPIRY);
		assertThat(call.strike()).isEqualByComparingTo("17350");
		assertThat(call.type()).isEqualTo(Instrument.CALL);
		assertThat(call.name()).isEqualTo("NIFTY");
		assertThat(call.lotSize()).isEqualTo(65);
		assertThat(instrument("NFO:NIFTY26DECFUT").type()).isEqualTo(Instrument.FUTURE);
		assertThat(instrument("NSE:NIFTY 50").segment()).isEqualTo(Instrument.INDEX_SEGMENT);
		assertThat(instrument("NSE:SBIN").brokerSymbol()).isEqualTo("NSE:SBIN-EQ");
	}

	@Test
	void theListsNeedNoLoginAndGiveTheLastClosesOpenInterestAndSocketNames() {
		assertThat(instruments.needsLogin()).isFalse();
		instruments.load(7);
		assertThat(instruments.previousOi(List.of("NFO:NIFTY26DECFUT", "NFO:NIFTY26DEC17350CE"))).containsExactly(Map.entry("NFO:NIFTY26DECFUT", 8544700L));
		assertThat(instruments.indexName(101000000026000L)).isEqualTo("Nifty 50");
		assertThat(instruments.indexName(121000000014L)).isEqualTo("METAL"); // not in the names' file: its own symbol
		assertThat(instruments.indexName(10100000003045L)).isNull();
		assertThat(instruments.expiryOf("NFO", "NIFTY", EXPIRY)).isEqualTo(1798538400L);
	}

	@Test
	void aMissingOrBrokenListIsNoListAtAll() {
		answer("/sym/NSE_FO_sym_master.json", 404, "gone");
		assertThatThrownBy(() -> instruments.load(7)).isInstanceOf(MarketDataException.class).hasMessageContaining("NSE_FO");
		answer("/sym/NSE_FO_sym_master.json", 200, "<html>maintenance</html>");
		assertThatThrownBy(() -> instruments.load(7)).isInstanceOf(RuntimeException.class);
	}

	// ---------------------------------------------------------------- candles

	@Test
	void candlesAreAskedBySymbolInEpochSecondsWithOpenInterestForContracts() {
		answer("/data/history", 200, "{\"s\":\"ok\",\"candles\":[[1798000200,100.5,102,99.5,101,1200,8500],[1798000500,101,101,101,101,0,8600]]}");
		FyersCandles candles = new FyersCandles(access, http, TestClock.IST);
		List<Candle> read = candles.candles(7, instrument("NFO:NIFTY26DECFUT"), Interval.FIVE_MINUTE, false, LocalDateTime.parse("2026-12-23T09:15:00"),
				LocalDateTime.parse("2026-12-23T10:00:00"));
		assertThat(read).hasSize(2);
		assertThat(read.getFirst()).isEqualTo(new Candle(1798000200L, new BigDecimal("100.5"), new BigDecimal("102"), new BigDecimal("99.5"),
				new BigDecimal("101"), 1200, 8500L));
		fyers.verify(getRequestedFor(urlPathEqualTo("/data/history")).withHeader("Authorization", equalTo("APP-100:tok"))
				.withQueryParam("symbol", equalTo("NSE:NIFTY26DECFUT")).withQueryParam("resolution", equalTo("5"))
				.withQueryParam("date_format", equalTo("0"))
				.withQueryParam("range_from", equalTo(Long.toString(TestClock.ist("2026-12-23T09:15:00").getEpochSecond())))
				.withQueryParam("range_to", equalTo(Long.toString(TestClock.ist("2026-12-23T10:00:00").getEpochSecond())))
				.withQueryParam("cont_flag", equalTo("0")).withQueryParam("oi_flag", equalTo("1")));
	}

	@Test
	void noCandlesIsAnAnswerAndThePlanSaysHowFarBackTheyGo() {
		answer("/data/history", 200, "{\"s\":\"no_data\",\"candles\":[]}");
		FyersCandles candles = new FyersCandles(access, http, TestClock.IST);
		assertThat(candles.candles(7, instrument("NSE:SBIN"), Interval.DAY, false, LocalDateTime.parse("2026-01-01T00:00:00"),
				LocalDateTime.parse("2026-01-02T00:00:00"))).isEmpty();
		assertThat(candles.earliest(7, Interval.MINUTE, LocalDate.of(2026, 12, 23))).isEqualTo(LocalDate.of(2026, 12, 23).minusDays(360));
		answer("/api/v3/profile", 200, "{\"s\":\"ok\",\"data\":{\"is_prime\":true}}");
		FyersCandles prime = new FyersCandles(access, new FyersHttp(settings, clock), TestClock.IST);
		assertThat(prime.earliest(7, Interval.MINUTE, LocalDate.of(2026, 12, 23))).isEqualTo(LocalDate.MIN);
	}

	// ---------------------------------------------------------------- quotes

	@Test
	void quotesOfFiftySymbolsAreOneRequestAndASymbolWithAnErrorIsLeftOut() {
		answer("/data/quotes", 200, """
				{"s":"ok","code":200,"d":[
				 {"n":"NSE:SBIN-EQ","s":"ok","v":{"lp":1092.5,"open_price":1082,"high_price":1099,"low_price":1075,"prev_close_price":1080,
				  "volume":1500000,"bid":1092.45,"ask":1092.55,"atp":1090.1,"tt":"1797984000"}},
				 {"n":"NSE:NIFTY50-INDEX","s":"error","v":{"code":-300,"errmsg":"invalid symbol"}}]}""");
		FyersQuotes quotes = new FyersQuotes(access, http, clock);
		assertThat(quotes.perRequest()).isEqualTo(50);
		List<Tick> ticks = quotes.quotes(7, List.of(instrument("NSE:SBIN"), instrument("NSE:NIFTY 50")));
		assertThat(ticks).singleElement().satisfies(t -> {
			assertThat(t.token()).isEqualTo(10100000003045L);
			assertThat(t.lastPrice()).isEqualByComparingTo("1092.5");
			assertThat(t.close()).isEqualByComparingTo("1080");
			assertThat(t.averagePrice()).isEqualByComparingTo("1090.1");
			assertThat(t.bestAsk().price()).isEqualByComparingTo("1092.55");
			assertThat(t.source()).isEqualTo(Tick.REST);
		});
		fyers.verify(getRequestedFor(urlPathEqualTo("/data/quotes")).withQueryParam("symbols", equalTo("NSE:SBIN-EQ,NSE:NIFTY50-INDEX")));
	}

	/** What Fyers answers after the close: its previous close is already the day's own. */
	@Test
	void afterTheCloseTheDaysChangeIsStillCountedFromTheDayBefore() {
		answer("/data/quotes", 200, """
				{"s":"ok","code":200,"d":[
				 {"n":"NSE:NIFTY50-INDEX","s":"ok","v":{"lp":25280.4,"ch":-245.6,"chp":-0.96,"prev_close_price":25280.4,"tt":"1798243200"}}]}""");
		assertThat(new FyersQuotes(access, http, clock).quotes(7, List.of(instrument("NSE:NIFTY 50")))).singleElement()
				.satisfies(t -> assertThat(t.close()).isEqualByComparingTo("25526"));
	}

	// ---------------------------------------------------------------- open interest

	@Test
	void aChainsOpenInterestIsReadInTheBackgroundOnceAMinute() {
		answer("/data/options-chain-v3", 200, """
				{"s":"ok","data":{"optionsChain":[{"fyToken":"101000000026000","ltp":25300},{"fyToken":"101126122935068","oi":12345,"strike_price":17350}]}}""");
		Instrument call = instrument("NFO:NIFTY26DEC17350CE");
		FyersOpenInterest oi = new FyersOpenInterest(access, http, instruments, Duration.ofSeconds(60), Runnable::run, clock);
		Window window = new Window("NFO", "NIFTY", EXPIRY, instrument("NSE:NIFTY 50"), List.of(call), call.strike(), 5);
		assertThat(oi.now(7, window)).containsExactly(Map.entry(call.token(), 12345L));
		oi.now(7, window);
		fyers.verify(1, getRequestedFor(urlPathEqualTo("/data/options-chain-v3")).withQueryParam("symbol", equalTo("NSE:NIFTY50-INDEX"))
				.withQueryParam("strikecount", equalTo("5")).withQueryParam("timestamp", equalTo("1798538400")));
		clock.advance(Duration.ofSeconds(61));
		answer("/data/options-chain-v3", 500, "");
		assertThat(oi.now(7, window)).containsEntry(call.token(), 12345L); // the last one known
	}

	// ---------------------------------------------------------------- refusals

	private Reason refusal(int status, String body) {
		answer("/data/quotes", status, body);
		try {
			new FyersQuotes(access, http, clock).quotes(7, List.of(instrument("NSE:SBIN")));
			throw new AssertionError("not refused");
		} catch (MarketDataException e) {
			return e.reason();
		}
	}

	@Test
	void aRefusalSaysWhatToDoWhateverTheStatusItCameWith() {
		assertThat(refusal(200, "{\"s\":\"error\",\"code\":-16,\"message\":\"Could not authenticate the user\"}")).isEqualTo(Reason.NOT_LOGGED_IN);
		assertThat(refusal(401, "{\"s\":\"error\",\"code\":-8,\"message\":\"Your token has expired\"}")).isEqualTo(Reason.NOT_LOGGED_IN);
		assertThat(refusal(200, "{\"s\":\"error\",\"code\":-300,\"message\":\"Invalid symbol\"}")).isEqualTo(Reason.INVALID);
		assertThat(refusal(403, "{\"s\":\"error\",\"code\":-1,\"message\":\"no permission\"}")).isEqualTo(Reason.UNAVAILABLE);
		assertThat(refusal(503, "<html>down</html>")).isEqualTo(Reason.UNAVAILABLE);
	}

	@Test
	void afterTooManyRequestsNothingIsSentForAMinute() {
		assertThat(refusal(429, "{\"s\":\"error\",\"code\":-429,\"message\":\"request limit reached\"}")).isEqualTo(Reason.RATE_LIMITED);
		answer("/data/quotes", 200, "{\"s\":\"ok\",\"d\":[]}");
		FyersQuotes quotes = new FyersQuotes(access, http, clock);
		assertThatThrownBy(() -> quotes.quotes(7, List.of(instrument("NSE:SBIN")))).extracting(e -> ((MarketDataException) e).reason())
				.isEqualTo(Reason.RATE_LIMITED);
		fyers.verify(1, getRequestedFor(urlPathEqualTo("/data/quotes")));
	}

	@Test
	void thePlanIsAskedOnceAndTheSmallerOneIsTakenWhenItIsNotSaid() {
		answer("/api/v3/profile", 500, "");
		BrokerSession session = new BrokerSession("APP-100", "tok");
		assertThat(http.plan(session)).isEqualTo(settings.standard());
		answer("/api/v3/profile", 200, "{\"s\":\"ok\",\"data\":{\"is_prime\":true}}");
		assertThat(http.plan(session)).isEqualTo(settings.standard());
		clock.advance(Duration.ofMinutes(6));
		assertThat(http.plan(session)).isEqualTo(settings.prime());
		http.plan(session);
		fyers.verify(2, getRequestedFor(urlPathEqualTo("/api/v3/profile")));
	}
}
