package com.algotrade.orderservice.fyers;

import static com.algotrade.orderservice.fyers.FyersApi.USER;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.BasketMargin;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.BrokerHolding;
import com.algotrade.orderservice.broker.model.BrokerPosition;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/** The trader's Fyers account: funds, positions, holdings, margin, and re-booking a position. */
class FyersAccountTest {

	static final String MARGIN = "/multiorder/margin";
	static final MarginOrder BUY = new MarginOrder("NFO:NIFTY26D3124100CE", OrderSide.BUY, OrderType.LIMIT, Product.NRML, 75,
			new BigDecimal("95.50"), null);
	static final MarginOrder SELL = new MarginOrder("NFO:NIFTY26D3124000CE", OrderSide.SELL, OrderType.MARKET, Product.NRML, 75,
			null, null);
	static FyersApi api;

	Broker broker;

	@BeforeAll
	static void start() {
		api = new FyersApi();
	}

	@AfterAll
	static void stop() {
		api.server.stop();
	}

	@BeforeEach
	void setUp() {
		api.reset();
		broker = api.broker(Clock.systemUTC());
	}

	static String marginBody(String... orders) {
		return "{\"data\":[" + String.join(",", orders) + "]}";
	}

	static final String BUY_JSON = """
			{"symbol":"NSE:NIFTY26D3124100CE","qty":75,"side":1,"type":1,"productType":"MARGIN","limitPrice":95.5,"stopPrice":0}""";
	static final String SELL_JSON = """
			{"symbol":"NSE:NIFTY26D3124000CE","qty":75,"side":-1,"type":2,"productType":"MARGIN","limitPrice":0,"stopPrice":0}""";

	void margin(String body, String total) {
		api.server.stubFor(post(MARGIN).withRequestBody(equalToJson(body)).willReturn(okJson(
				"{\"s\":\"ok\",\"code\":200,\"message\":\"\",\"data\":{\"margin_avail\":900,\"margin_total\":" + total
						+ ",\"margin_new_order\":5000}}")));
	}

	void positions(String positions) {
		api.on("GET", "/positions", okJson("{\"s\":\"ok\",\"code\":200,\"netPositions\":[" + positions + "],\"overall\":{}}"));
	}

	static String position(String symbol, int segment, String product, int quantity, int carried) {
		return """
				{"symbol":"%s","id":"%s-%s","segment":%d,"exchange":10,"productType":"%s","netQty":%d,"netAvg":95.25,
				 "ltp":97.5,"pl":168.75,"cfBuyQty":%d,"cfSellQty":0,"qtyMulti_com":1,"rbiRefRate":1}""".formatted(symbol, symbol,
				product, segment, product, quantity, carried);
	}

	// ---------------------------------------------------------------- funds

	@Test
	void fundsAreTheAvailableBalanceOfTheInstrumentsSegmentAskedOnce() {
		api.on("GET", "/funds", okJson("""
				{"s":"ok","code":200,"message":"","fund_limit":[
				 {"id":1,"title":"Total Balance","equityAmount":58000.5,"commodityAmount":900},
				 {"id":10,"title":"Available Balance","equityAmount":41250.75,"commodityAmount":800}]}"""));

		assertThat(broker.account().availableFunds(USER, "NSE:INFY")).isEqualByComparingTo("41250.75");
		assertThat(broker.account().availableFunds(USER, "MCX:CRUDEOIL26JANFUT")).isEqualByComparingTo("800");
		api.server.verify(1, getRequestedFor(urlEqualTo("/funds")));
	}

	@Test
	void whatCannotBeReadIsSaidNeverMadeUp() {
		api.on("GET", "/funds", okJson("{\"s\":\"ok\",\"code\":200,\"fund_limit\":[]}"));
		reason(Reason.UNAVAILABLE, () -> broker.account().availableFunds(USER, "NSE:INFY"));
		api.on("GET", "/positions", FyersApi.refused(500, -99, "down"));
		reason(Reason.UNAVAILABLE, () -> broker.account().positions(USER));
		api.on("GET", "/holdings", FyersApi.refused(401, -16, "Could not authenticate the user"));
		reason(Reason.NOT_LOGGED_IN, () -> broker.account().holdings(USER));
		api.loggedOut.add(USER);
		reason(Reason.NOT_LOGGED_IN, () -> broker.account().positions(USER));
	}

	static void reason(Reason reason, org.assertj.core.api.ThrowableAssert.ThrowingCallable read) {
		assertThatThrownBy(read).isInstanceOfSatisfying(BrokerDataException.class,
				e -> assertThat(e.reason()).isEqualTo(reason));
	}

	// ---------------------------------------------------------------- positions and holdings

	@Test
	void positionsHaveAlgoTradesNamesAndUnknownProductsAreLeftOut() {
		positions(position("NSE:NIFTY26D3124100CE", 11, "MARGIN", -75, 75) + ","
				+ position("NSE:INFY-EQ", 10, "INTRADAY", 5, 0) + "," + position("NSE:INFY-EQ", 10, "BO", 5, 0));

		List<BrokerPosition> found = broker.account().positions(USER);

		assertThat(found).extracting(BrokerPosition::instrument).containsExactly("NFO:NIFTY26D3124100CE", "NSE:INFY");
		assertThat(found.getFirst().product()).isEqualTo(Product.NRML);
		assertThat(found.getFirst().quantity()).isEqualTo(-75);
		assertThat(found.getFirst().averagePrice()).isEqualByComparingTo("95.25");
		assertThat(found).extracting(BrokerPosition::overnight).containsExactly(true, false);
	}

	@Test
	void holdingsAreWhatIsLeftAfterTodaysSales() {
		api.on("GET", "/holdings", okJson("""
				{"s":"ok","code":200,"holdings":[
				 {"symbol":"NSE:INFY-EQ","segment":10,"exchange":10,"holdingType":"HLD","quantity":10,"remainingQuantity":6,
				  "qty_t1":2,"costPrice":1400.5,"ltp":1500,"pl":597},
				 {"symbol":"INF846K01EW2","segment":10,"holdingType":"MF","quantity":3,"remainingQuantity":3}],"overall":{}}"""));

		assertThat(broker.account().holdings(USER)).singleElement().satisfies(h -> {
			assertThat(h.instrument()).isEqualTo("NSE:INFY");
			assertThat(h.quantity()).isEqualTo(6);
			assertThat(h.t1Quantity()).isEqualTo(2);
			assertThat(h.averagePrice()).isEqualByComparingTo("1400.5");
		}).extracting(BrokerHolding::pnl).satisfies(pnl -> assertThat((BigDecimal) pnl).isEqualByComparingTo("597"));
	}

	// ---------------------------------------------------------------- margin

	@Test
	void anOrdersMarginIsWhatItNeedsBeyondWhatIsBlocked() {
		margin(marginBody(BUY_JSON), "7162.5");

		assertThat(broker.account().requiredMargin(USER, BUY).orElseThrow()).isEqualByComparingTo("7162.5");
	}

	@Test
	void aBasketShowsWhatPricingTogetherSaves() {
		margin(marginBody(BUY_JSON), "7000");
		margin(marginBody(SELL_JSON), "120000");
		margin(marginBody(BUY_JSON, SELL_JSON), "32000");

		BasketMargin basket = broker.account().basketMargin(USER, List.of(BUY, SELL)).orElseThrow();

		assertThat(basket.combined()).isEqualByComparingTo("32000");
		assertThat(basket.separate()).isEqualByComparingTo("127000");
		assertThat(basket.benefit()).isEqualByComparingTo("95000");
	}

	@Test
	void anUnreadableMarginIsUnavailable() {
		api.on("POST", MARGIN, okJson("{\"s\":\"ok\",\"code\":200,\"data\":{}}"));
		reason(Reason.UNAVAILABLE, () -> broker.account().requiredMargin(USER, BUY));
	}

	// ---------------------------------------------------------------- changing a position's product

	@Test
	void anIntradayPositionIsTakenToDelivery() {
		api.on("POST", "/positions", okJson("{\"s\":\"ok\",\"code\":200,\"message\":\"Position converted\"}"));

		assertThat(broker.conversion().orElseThrow().convert(new ConvertRequest(USER, "NSE:INFY", OrderSide.BUY, 5, Product.MIS, Product.CNC,
				false))).isInstanceOf(SendResult.Accepted.class);
		api.server.verify(1, postRequestedFor(urlEqualTo("/positions")).withRequestBody(equalToJson("""
				{"symbol":"NSE:INFY-EQ-INTRADAY","overnight":0,"positionSide":1,"convertQty":5,"convertFrom":"INTRADAY",
				 "convertTo":"CNC"}""")));
	}

	@Test
	void conversionsFyersDoesNotDoAreNotSent() {
		for (Product[] pair : new Product[][] { { Product.CNC, Product.MIS }, { Product.MTF, Product.CNC },
				{ Product.MIS, Product.MTF }, { Product.MIS, Product.NRML } }) {
			assertThat(broker.conversion().orElseThrow().convert(new ConvertRequest(USER, "NSE:INFY", OrderSide.BUY, 5, pair[0], pair[1],
					false))).as(pair[0] + " to " + pair[1]).isInstanceOf(SendResult.Rejected.class);
		}
		api.server.verify(0, postRequestedFor(urlEqualTo("/positions")));
	}

	@Test
	void thePositionInOneProductIsCounted() {
		positions(position("NSE:INFY-EQ", 10, "INTRADAY", 5, 0) + "," + position("NSE:INFY-EQ", 10, "CNC", 3, 0));

		assertThat(broker.conversion().orElseThrow().positionQuantity(USER, "NSE:INFY", Product.CNC)).contains(3);
		assertThat(broker.conversion().orElseThrow().positionQuantity(USER, "BSE:INFY", Product.CNC)).contains(0);
	}
}
