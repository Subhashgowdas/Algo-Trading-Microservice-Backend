package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.broker.http.BrokerCalls;
import com.algotrade.orderservice.broker.http.DirectRoute;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerPosition;
import com.algotrade.orderservice.broker.model.ConvertRequest;
import com.algotrade.orderservice.broker.model.MarginOrder;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.port.PositionConversion;
import com.algotrade.orderservice.support.MutableClock;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/**
 * Positions and holdings at Kite (GET /portfolio/positions, GET /portfolio/holdings) and converting
 * a position's product (PUT /portfolio/positions), with the answers as Kite gives them.
 */
class ZerodhaPortfolioContractTest {

	static final long USER = 7;

	static WireMockServer kite;
	MutableClock clock = new MutableClock(Instant.parse("2026-12-18T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	Optional<BrokerSession> session = Optional.of(ZerodhaContractTest.SESSION);
	PositionConversion broker;
	ZerodhaAccount data;

	static final String POSITIONS = """
			{"status":"success","data":{
			 "net":[
			  {"tradingsymbol":"INFY","exchange":"NSE","instrument_token":408065,"product":"MIS","quantity":10,
			   "overnight_quantity":0,"average_price":1480.5,"last_price":1500,"pnl":195,"m2m":195},
			  {"tradingsymbol":"INFY","exchange":"NSE","instrument_token":408065,"product":"CNC","quantity":-3,
			   "overnight_quantity":5,"average_price":1400,"last_price":1500,"pnl":-300,"m2m":0},
			  {"tradingsymbol":"NIFTY26DECFUT","exchange":"NFO","instrument_token":1,"product":"CO","quantity":50,
			   "overnight_quantity":0,"average_price":24000,"last_price":24010,"pnl":500,"m2m":500}],
			 "day":[]}}""";

	static final String HOLDINGS = """
			{"status":"success","data":[
			 {"tradingsymbol":"TCS","exchange":"NSE","isin":"INE467B01029","quantity":4,"t1_quantity":1,
			  "average_price":3000,"last_price":3100.5,"pnl":400,"day_change_percentage":1.25}]}""";

	@BeforeAll
	static void start() {
		kite = new WireMockServer(wireMockConfig().dynamicPort());
		kite.start();
		WireMocks.warmUp(kite);
	}

	@AfterAll
	static void stop() {
		kite.stop();
	}

	@BeforeEach
	void reset() {
		kite.resetAll();
		kite.stubFor(get(urlEqualTo("/portfolio/positions")).willReturn(okJson(POSITIONS)));
		kite.stubFor(get(urlEqualTo("/portfolio/holdings")).willReturn(okJson(HOLDINGS)));
		kite.stubFor(put(urlEqualTo("/portfolio/positions")).willReturn(okJson("{\"status\":\"success\",\"data\":true}")));
		broker = ZerodhaContractTest.broker(kite, () -> session).broker().conversion().orElseThrow();
		BrokerSessions sessions = new BrokerSessions() {
			@Override
			public Optional<BrokerSession> find(long userId) {
				return session;
			}

			@Override
			public void forget(long userId) {}
		};
		data = new ZerodhaAccount(new BrokerCalls(new DirectRoute(new ZerodhaProperties(true, URI.create(kite.baseUrl()),
				"CNC", "-1", Duration.ofSeconds(1), Duration.ofMillis(800)).address(), sessions,
				new KiteAnswers()), new KiteAnswers()), clock);
	}

	static ConvertRequest misToCnc() {
		return new ConvertRequest(USER, "NSE:INFY", OrderSide.BUY, 10, Product.MIS, Product.CNC, false);
	}

	@Test
	void positionsAreTheDaysNetOnesInProductsAlgoTradeTrades() {
		assertThat(data.positions(USER)).containsExactly(
				new BrokerPosition("NSE:INFY", Product.MIS, 10, new java.math.BigDecimal("1480.5"),
						new java.math.BigDecimal("1500"), new java.math.BigDecimal("195"), false),
				new BrokerPosition("NSE:INFY", Product.CNC, -3, new java.math.BigDecimal("1400"),
						new java.math.BigDecimal("1500"), new java.math.BigDecimal("-300"), true));
	}

	@Test
	void positionsAreReadAtMostEveryFewSeconds() {
		data.positions(USER);
		data.positions(USER);
		kite.verify(1, getRequestedFor(urlEqualTo("/portfolio/positions")));

		clock.advance(ZerodhaAccount.PORTFOLIO_FOR);
		data.positions(USER);
		kite.verify(2, getRequestedFor(urlEqualTo("/portfolio/positions")));
	}

	@Test
	void holdingsAreTheDematShares() {
		assertThat(data.holdings(USER)).singleElement().satisfies(h -> {
			assertThat(h.instrument()).isEqualTo("NSE:TCS");
			assertThat(h.quantity()).isEqualTo(4);
			assertThat(h.t1Quantity()).isEqualTo(1);
			assertThat(h.lastPrice()).isEqualByComparingTo("3100.5");
			assertThat(h.dayChangePercent()).isEqualByComparingTo("1.25");
		});
	}

	@Test
	void unreadablePositionsSayWhy() {
		session = Optional.empty();
		assertThatThrownBy(() -> data.holdings(USER)).isInstanceOf(BrokerDataException.class);
	}

	@Test
	void aConversionIsAPutWithTheOldAndNewProduct() {
		assertThat(broker.convert(misToCnc())).isInstanceOf(SendResult.Accepted.class);

		kite.verify(putRequestedFor(urlEqualTo("/portfolio/positions"))
				.withFormParam("exchange", equalTo("NSE"))
				.withFormParam("tradingsymbol", equalTo("INFY"))
				.withFormParam("transaction_type", equalTo("BUY"))
				.withFormParam("position_type", equalTo("day"))
				.withFormParam("quantity", equalTo("10"))
				.withFormParam("old_product", equalTo("MIS"))
				.withFormParam("new_product", equalTo("CNC")));
	}

	@Test
	void anOvernightPositionIsConvertedAsOvernight() {
		broker.convert(new ConvertRequest(USER, "NSE:INFY", OrderSide.SELL, 5, Product.CNC, Product.MIS, true));

		kite.verify(putRequestedFor(urlEqualTo("/portfolio/positions"))
				.withFormParam("transaction_type", equalTo("SELL"))
				.withFormParam("position_type", equalTo("overnight")));
	}

	@Test
	void aConversionKiteRefusesIsRejected() {
		kite.stubFor(put(urlEqualTo("/portfolio/positions")).willReturn(aResponse().withStatus(400)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"status\":\"error\",\"message\":\"Insufficient funds\",\"error_type\":\"MarginException\"}")));

		assertThat(broker.convert(misToCnc())).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.message()).contains("Insufficient funds"));
	}

	@Test
	void aConversionKiteWouldNotTakeIsNotSent() {
		SendResult result = broker.convert(new ConvertRequest(USER, "NSE:INFY", OrderSide.BUY, 10, Product.MIS,
				Product.NRML, false));

		assertThat(result).isInstanceOf(SendResult.Rejected.class);
		kite.verify(0, putRequestedFor(urlEqualTo("/portfolio/positions")));
	}

	@Test
	void theNetQuantityInAProductTellsWhetherAConversionHappened() {
		assertThat(broker.positionQuantity(USER, "NSE:INFY", Product.MIS)).contains(10);
		assertThat(broker.positionQuantity(USER, "NSE:INFY", Product.CNC)).contains(-3);
		assertThat(broker.positionQuantity(USER, "NSE:TCS", Product.CNC)).contains(0);
	}

	@Test
	void positionsThatCannotBeReadAreAnError() {
		kite.stubFor(get(urlEqualTo("/portfolio/positions")).willReturn(aResponse().withStatus(503)));

		assertThatThrownBy(() -> broker.positionQuantity(USER, "NSE:INFY", Product.MIS))
				.isInstanceOf(RuntimeException.class);
	}

	// ---------------------------------------------------------------- basket margin

	static final String BASKET = "/margins/basket?consider_positions=true&mode=compact";

	static java.util.List<com.algotrade.orderservice.broker.model.MarginOrder> hedge() {
		return java.util.List.of(
				new com.algotrade.orderservice.broker.model.MarginOrder("NFO:NIFTY26DEC24000CE", OrderSide.SELL,
						com.algotrade.orderservice.trading.OrderType.LIMIT, Product.NRML, 75, new java.math.BigDecimal("120.5"),
						null),
				new com.algotrade.orderservice.broker.model.MarginOrder("NFO:NIFTY26DEC24500CE", OrderSide.BUY,
						com.algotrade.orderservice.trading.OrderType.MARKET, Product.NRML, 75, null, null));
	}

	@Test
	void aBasketIsPricedTogetherAsJsonCountingOpenPositions() {
		kite.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo(BASKET)).willReturn(okJson("""
				{"status":"success","data":{
				 "initial":{"type":"","tradingsymbol":"","exchange":"","total":150000.5},
				 "final":{"type":"","tradingsymbol":"","exchange":"","total":42000.25},
				 "orders":[{"type":"equity","tradingsymbol":"NIFTY26DEC24000CE","exchange":"NFO","total":147000},
				           {"type":"equity","tradingsymbol":"NIFTY26DEC24500CE","exchange":"NFO","total":3000.5}],
				 "charges":{"total":0}}}""")));

		var margin = data.basketMargin(USER, hedge()).orElseThrow();

		assertThat(margin.separate()).isEqualByComparingTo("150000.5");
		assertThat(margin.combined()).isEqualByComparingTo("42000.25");
		assertThat(margin.benefit()).isEqualByComparingTo("108000.25");
		assertThat(margin.each()).containsExactly(new java.math.BigDecimal("147000"), new java.math.BigDecimal("3000.5"));
		kite.verify(com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(urlEqualTo(BASKET))
				.withHeader("Content-Type", com.github.tomakehurst.wiremock.client.WireMock.containing("application/json"))
				.withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.equalToJson("""
						[{"exchange":"NFO","tradingsymbol":"NIFTY26DEC24000CE","transaction_type":"SELL","variety":"regular",
						  "product":"NRML","order_type":"LIMIT","quantity":75,"price":120.5,"trigger_price":0},
						 {"exchange":"NFO","tradingsymbol":"NIFTY26DEC24500CE","transaction_type":"BUY","variety":"regular",
						  "product":"NRML","order_type":"MARKET","quantity":75,"price":0,"trigger_price":0}]""")));
	}

	@Test
	void aBasketMarginKiteRefusesSaysWhy() {
		kite.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlEqualTo(BASKET)).willReturn(aResponse()
				.withStatus(400).withHeader("Content-Type", "application/json")
				.withBody("{\"status\":\"error\",\"message\":\"Invalid tradingsymbol\",\"error_type\":\"InputException\"}")));

		assertThatThrownBy(() -> data.basketMargin(USER, hedge())).isInstanceOf(BrokerDataException.class)
				.hasMessageContaining("Invalid tradingsymbol");
	}

	@Test
	void anEmptyBasketNeedsNoMarginAndAsksNothing() {
		assertThat(data.basketMargin(USER, java.util.List.of()).orElseThrow().combined()).isEqualByComparingTo("0");
		kite.verify(0, com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(urlEqualTo(BASKET)));
	}
}
