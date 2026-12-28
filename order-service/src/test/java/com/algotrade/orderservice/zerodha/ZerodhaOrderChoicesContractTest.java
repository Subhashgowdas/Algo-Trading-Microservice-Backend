package com.algotrade.orderservice.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.matching.RequestPatternBuilder;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderType;

/**
 * Every variety, order type, product and validity the adapter can send, against a simulated Kite
 * Connect v3: the URL, the form, and what Zerodha's rules refuse before anything is sent. Each
 * accepted order is answered as Kite does: {@code {"status":"success","data":{"order_id":...}}}.
 */
class ZerodhaOrderChoicesContractTest {

	static final long USER = 7;
	static final String TAG = "AT0ABC123XYZ45";
	static final String OK = "{\"status\":\"success\",\"data\":{\"order_id\":\"151220000000000\"}}";

	static WireMockServer kite;

	Broker broker;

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
		kite.stubFor(post(anyUrl()).willReturn(okJson(OK)));
		kite.stubFor(delete(anyUrl()).willReturn(okJson(OK)));
		broker = ZerodhaContractTest.broker(kite, () -> Optional.of(ZerodhaContractTest.SESSION)).broker();
	}

	static OrderOptions options(Variety variety, Product product, Validity validity) {
		return new OrderOptions(variety, product, validity, null, null, null);
	}

	static OrderRequest order(String instrument, OrderSide side, OrderType type, int quantity, String limit,
			String trigger, OrderOptions options) {
		return new OrderRequest(USER, TAG, instrument, side, type, quantity, limit == null ? null : new BigDecimal(limit),
				trigger == null ? null : new BigDecimal(trigger), options);
	}

	static RequestPatternBuilder sent(String path) {
		return postRequestedFor(urlEqualTo(path)).withFormParam("tag", equalTo(TAG));
	}

	SendResult place(OrderRequest request) {
		return broker.orders().place(request);
	}

	// ---------------------------------------------------------------- variety

	@Test
	void aRegularOrderGoesToOrdersRegularWithNoExtras() {
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 10, "1500", null,
				OrderOptions.regular(Product.CNC)))).isEqualTo(new SendResult.Accepted("151220000000000"));

		kite.verify(1, sent("/orders/regular")
				.withFormParam("product", equalTo("CNC"))
				.withFormParam("validity", equalTo("DAY"))
				.withFormParam("validity_ttl", absent())
				.withFormParam("disclosed_quantity", absent())
				.withFormParam("iceberg_legs", absent())
				.withFormParam("iceberg_quantity", absent()));
	}

	@Test
	void anAfterMarketOrderGoesToOrdersAmo() {
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 10, "1500", null,
				options(Variety.AMO, Product.CNC, Validity.DAY)))).isInstanceOf(SendResult.Accepted.class);

		kite.verify(1, sent("/orders/amo")
				.withFormParam("order_type", equalTo("LIMIT"))
				.withFormParam("price", equalTo("1500")));
	}

	@ParameterizedTest(name = "{0} units in {1} legs: {2} a leg")
	@CsvSource({ "100, 2, 50", "100, 3, 34", "50, 50, 1", "7, 2, 4" })
	void anIcebergOrderGoesToOrdersIcebergWithItsLegs(int quantity, int legs, int perLeg) {
		// at Rs 15,000 a share each is worth Rs 1,00,000 or more, Zerodha's least for an equity iceberg
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, quantity, "15000", null,
				new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, legs))))
				.isInstanceOf(SendResult.Accepted.class);

		kite.verify(1, sent("/orders/iceberg")
				.withFormParam("quantity", equalTo(Integer.toString(quantity)))
				.withFormParam("iceberg_legs", equalTo(Integer.toString(legs)))
				.withFormParam("iceberg_quantity", equalTo(Integer.toString(perLeg))));
	}

	// ---------------------------------------------------------------- order type

	static Stream<Arguments> types() {
		return Stream.of(
				Arguments.of(OrderType.MARKET, null, null, "MARKET"),
				Arguments.of(OrderType.LIMIT, "1500.50", null, "LIMIT"),
				Arguments.of(OrderType.SL, "1480.05", "1481.00", "SL"),
				Arguments.of(OrderType.SL_M, null, "1481.00", "SL-M"));
	}

	/** Price only with LIMIT and SL, trigger only with SL and SL-M, market protection only with MARKET and SL-M. */
	@ParameterizedTest(name = "{0}")
	@MethodSource("types")
	void eachOrderTypeCarriesExactlyItsPrices(OrderType type, String limit, String trigger, String kiteType) {
		assertThat(place(order("NSE:INFY", OrderSide.SELL, type, 10, limit, trigger, OrderOptions.regular(Product.CNC))))
				.isInstanceOf(SendResult.Accepted.class);

		boolean protectedType = type == OrderType.MARKET || type == OrderType.SL_M;
		kite.verify(1, sent("/orders/regular")
				.withFormParam("order_type", equalTo(kiteType))
				.withFormParam("price", limit == null ? absent() : equalTo(new BigDecimal(limit).stripTrailingZeros().toPlainString()))
				.withFormParam("trigger_price", trigger == null ? absent() : equalTo(new BigDecimal(trigger).stripTrailingZeros().toPlainString()))
				.withFormParam("market_protection", protectedType ? equalTo("-1") : absent()));
	}

	@Test
	void aStopLossLimitNeedsBothItsPrices() {
		assertThat(place(order("NSE:INFY", OrderSide.SELL, OrderType.SL, 10, null, "1481", OrderOptions.regular(Product.CNC))))
				.isInstanceOf(SendResult.Rejected.class);
		assertThat(place(order("NSE:INFY", OrderSide.SELL, OrderType.SL, 10, "1480", null, OrderOptions.regular(Product.CNC))))
				.isInstanceOf(SendResult.Rejected.class);
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	// ---------------------------------------------------------------- product

	/** CNC and MTF: equity delivery. NRML: derivatives, currency, commodity. MIS: intraday anywhere. */
	@ParameterizedTest(name = "{1} on {0}")
	@CsvSource({
			"NSE:INFY, CNC", "BSE:INFY, CNC", "NSE:INFY, MTF", "BSE:INFY, MTF",
			"NSE:INFY, MIS", "NFO:NIFTY26DECFUT, MIS", "MCX:CRUDEOIL26DECFUT, MIS",
			"NFO:NIFTY26DECFUT, NRML", "BFO:SENSEX26DECFUT, NRML", "MCX:CRUDEOIL26DECFUT, NRML",
			"CDS:USDINR26DECFUT, NRML", "BCD:USDINR26DECFUT, NRML" })
	void eachProductIsSentWhereZerodhaTakesIt(String instrument, Product product) {
		assertThat(place(order(instrument, OrderSide.BUY, OrderType.MARKET, 1, null, null, OrderOptions.regular(product))))
				.isInstanceOf(SendResult.Accepted.class);

		kite.verify(1, sent("/orders/regular")
				.withFormParam("exchange", equalTo(instrument.substring(0, 3)))
				.withFormParam("product", equalTo(product.name())));
	}

	@ParameterizedTest(name = "{1} on {0}")
	@CsvSource({ "NFO:NIFTY26DECFUT, CNC", "MCX:CRUDEOIL26DECFUT, MTF", "CDS:USDINR26DECFUT, CNC",
			"NSE:INFY, NRML", "BSE:INFY, NRML" })
	void aProductOnTheWrongExchangeIsNeverSent(String instrument, Product product) {
		assertThat(place(order(instrument, OrderSide.BUY, OrderType.MARKET, 1, null, null, OrderOptions.regular(product))))
				.isInstanceOfSatisfying(SendResult.Rejected.class, r -> assertThat(r.message())
						.startsWith("Not sent").contains(product.name()));
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	// ---------------------------------------------------------------- validity

	@ParameterizedTest(name = "{0}")
	@EnumSource(value = Validity.class, names = { "DAY", "IOC" })
	void dayAndIocAreSentWithoutMinutes(Validity validity) {
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 10, "1500", null,
				options(Variety.REGULAR, Product.CNC, validity)))).isInstanceOf(SendResult.Accepted.class);

		kite.verify(1, sent("/orders/regular")
				.withFormParam("validity", equalTo(validity.name()))
				.withFormParam("validity_ttl", absent()));
	}

	@ParameterizedTest(name = "TTL {0} minutes")
	@CsvSource({ "1", "5", "375" })
	void aTtlOrderCarriesItsMinutes(int minutes) {
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 10, "1500", null,
				new OrderOptions(Variety.REGULAR, Product.CNC, Validity.TTL, minutes, null, null))))
				.isInstanceOf(SendResult.Accepted.class);

		kite.verify(1, sent("/orders/regular")
				.withFormParam("validity", equalTo("TTL"))
				.withFormParam("validity_ttl", equalTo(Integer.toString(minutes))));
	}

	// ---------------------------------------------------------------- disclosed quantity

	@Test
	void anEquityOrderMayShowLessThanItsQuantity() {
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 100, "1500", null,
				new OrderOptions(Variety.REGULAR, Product.CNC, Validity.DAY, null, 10, null))))
				.isInstanceOf(SendResult.Accepted.class);

		kite.verify(1, sent("/orders/regular").withFormParam("disclosed_quantity", equalTo("10")));
	}

	// ---------------------------------------------------------------- what Zerodha would refuse

	static Stream<Arguments> refused() {
		return Stream.of(
				Arguments.of("iceberg in one leg", "NSE:INFY", OrderType.LIMIT, 100,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 1)),
				Arguments.of("iceberg in 51 legs", "NSE:INFY", OrderType.LIMIT, 100,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 51)),
				Arguments.of("iceberg without legs", "NSE:INFY", OrderType.LIMIT, 100,
						options(Variety.ICEBERG, Product.CNC, Validity.DAY)),
				Arguments.of("iceberg smaller than its legs", "NSE:INFY", OrderType.LIMIT, 3,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 4)),
				Arguments.of("iceberg at market", "NSE:INFY", OrderType.MARKET, 100,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 2)),
				Arguments.of("iceberg as SL-M", "NSE:INFY", OrderType.SL_M, 100,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 2)),
				Arguments.of("iceberg on MCX", "MCX:CRUDEOIL26DECFUT", OrderType.LIMIT, 100,
						new OrderOptions(Variety.ICEBERG, Product.NRML, Validity.DAY, null, null, 2)),
				Arguments.of("iceberg on BCD", "BCD:USDINR26DECFUT", OrderType.LIMIT, 100,
						new OrderOptions(Variety.ICEBERG, Product.NRML, Validity.DAY, null, null, 2)),
				Arguments.of("equity iceberg under Rs 1,00,000", "NSE:INFY", OrderType.LIMIT, 66,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 2)),
				Arguments.of("after-market order with minutes", "NSE:INFY", OrderType.LIMIT, 10,
						new OrderOptions(Variety.AMO, Product.CNC, Validity.TTL, 30, null, null)),
				Arguments.of("legs on a regular order", "NSE:INFY", OrderType.LIMIT, 100,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.DAY, null, null, 2)),
				Arguments.of("TTL without minutes", "NSE:INFY", OrderType.LIMIT, 10,
						options(Variety.REGULAR, Product.CNC, Validity.TTL)),
				Arguments.of("TTL of 0 minutes", "NSE:INFY", OrderType.LIMIT, 10,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.TTL, 0, null, null)),
				Arguments.of("TTL past the day", "NSE:INFY", OrderType.LIMIT, 10,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.TTL, 376, null, null)),
				Arguments.of("minutes on a DAY order", "NSE:INFY", OrderType.LIMIT, 10,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.DAY, 5, null, null)),
				Arguments.of("disclosed quantity on futures", "NFO:NIFTY26DECFUT", OrderType.LIMIT, 75,
						new OrderOptions(Variety.REGULAR, Product.NRML, Validity.DAY, null, 25, null)),
				Arguments.of("disclosed quantity above the quantity", "NSE:INFY", OrderType.LIMIT, 10,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.DAY, null, 11, null)),
				Arguments.of("disclosed quantity of 0", "NSE:INFY", OrderType.LIMIT, 10,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.DAY, null, 0, null)));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("refused")
	void whatZerodhaWouldRefuseIsNeverSent(String what, String instrument, OrderType type, int quantity,
			OrderOptions options) {
		String limit = type == OrderType.SL_M ? null : "1500";
		SendResult result = place(order(instrument, OrderSide.BUY, type, quantity, limit, "1480", options));

		assertThat(result).isInstanceOfSatisfying(SendResult.Rejected.class, r -> {
			assertThat(r.category()).isEqualTo(ErrorCategory.REJECTED_BY_BROKER);
			assertThat(r.message()).startsWith("Not sent: ");
		});
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void anEquityIcebergOfRs100000OrAnFAndOIcebergIsSent() {
		assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 67, "1500", null,
				new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 2))))
				.isInstanceOf(SendResult.Accepted.class); // Rs 1,00,500
		assertThat(place(order("NFO:NIFTY26DECFUT", OrderSide.BUY, OrderType.SL, 375, "24000", "23990",
				new OrderOptions(Variety.ICEBERG, Product.NRML, Validity.DAY, null, null, 5))))
				.isInstanceOf(SendResult.Accepted.class);
		kite.verify(2, sent("/orders/iceberg"));
	}

	@Test
	void anAfterMarketOrderMayBeDayOrIoc() {
		for (Validity validity : List.of(Validity.DAY, Validity.IOC)) {
			assertThat(place(order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 10, "1500", null,
					options(Variety.AMO, Product.CNC, validity)))).isInstanceOf(SendResult.Accepted.class);
		}
		kite.verify(2, sent("/orders/amo"));
	}

	/** The same rules answer a plan before it is decided; only the quantity is not known yet. */
	@Test
	void theSameRulesAnswerBeforeAnythingIsDecided() {
		assertThat(broker.rules().refusal("NSE:INFY", OrderType.MARKET, OrderOptions.regular(Product.CNC))).isEmpty();
		assertThat(broker.rules().refusal("NFO:NIFTY26DECFUT", OrderType.SL_M, OrderOptions.regular(Product.NRML))).isEmpty();
		assertThat(broker.rules().refusal("NSE:INFY", OrderType.LIMIT,
				new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 5))).isEmpty();
		assertThat(broker.rules().refusal("NFO:NIFTY26DECFUT", OrderType.MARKET, OrderOptions.regular(Product.CNC)))
				.hasValueSatisfying(reason -> assertThat(reason).startsWith("Zerodha would refuse it: ").contains("CNC"));
		assertThat(broker.rules().refusal("NSE:INFY", OrderType.LIMIT, options(Variety.REGULAR, Product.CNC, Validity.TTL)))
				.hasValueSatisfying(reason -> assertThat(reason).contains("TTL"));
		assertThat(broker.rules().refusal("NSE:INFY", OrderType.MARKET,
				new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 5)))
				.hasValueSatisfying(reason -> assertThat(reason).contains("LIMIT or SL")); // a market plan entry
		assertThat(broker.rules().refusal("NYSE:IBM", OrderType.MARKET, OrderOptions.regular(Product.CNC)))
				.hasValueSatisfying(reason -> assertThat(reason).contains("NYSE:IBM"));
		assertThat(kite.getAllServeEvents()).isEmpty();
	}

	@Test
	void slMarketOrdersAreRefusedForOptionsAndOnBseAndStopsGoThereAsSl() {
		for (String none : List.of("NFO:NIFTY26DEC24000CE", "NFO:RELIANCE26DEC1500PE", "MCX:CRUDEOIL26DEC6000CE", "BSE:INFY",
				"BFO:SENSEX26DECFUT")) {
			OrderOptions options = OrderOptions.regular(Product.MIS);
			assertThat(broker.rules().stopType(none)).as(none).isEqualTo(OrderType.SL);
			assertThat(broker.rules().refusal(none, OrderType.SL, options)).as(none).isEmpty();
			assertThat(broker.rules().refusal(none, OrderType.SL_M, options)).as(none)
					.hasValueSatisfying(reason -> assertThat(reason).contains("Use SL with a limit price"));
		}
		assertThat(broker.rules().stopType("NSE:INFY")).isEqualTo(OrderType.SL_M);
		assertThat(broker.rules().stopType("NFO:NIFTY26DECFUT")).isEqualTo(OrderType.SL_M);
	}

	@Test
	void theDefaultProductIsTheConfiguredOneForEquityAndNrmlForTheRest() {
		assertThat(broker.rules().defaultProduct("NSE:INFY")).isEqualTo(Product.CNC);
		assertThat(broker.rules().defaultProduct("BSE:INFY")).isEqualTo(Product.CNC);
		assertThat(broker.rules().defaultProduct("NFO:NIFTY26DECFUT")).isEqualTo(Product.NRML);
		assertThat(broker.rules().defaultProduct("MCX:CRUDEOIL26DECFUT")).isEqualTo(Product.NRML);

		Broker onMargin = new ZerodhaBroker(new ZerodhaProperties(true, URI.create(kite.baseUrl()), "MTF", "-1",
				Duration.ofSeconds(1), Duration.ofSeconds(1)), userId -> Optional.empty(), TestBrokers.NO_PRICES,
				Clock.systemUTC()).broker();
		assertThat(onMargin.rules().defaultProduct("NSE:INFY")).isEqualTo(Product.MTF);
		assertThat(onMargin.rules().defaultProduct("CDS:USDINR26DECFUT")).isEqualTo(Product.NRML);
	}

	// ---------------------------------------------------------------- the same answers on every variety

	/** An expired session and Kite's rate limit mean the same whichever URL the order went to; still one request. */
	@ParameterizedTest(name = "{0}")
	@EnumSource(value = Variety.class, mode = EnumSource.Mode.EXCLUDE, names = "GTT") // a GTT is not an order: see ZerodhaGttContractTest
	void anExpiredSessionAndTheRateLimitAreTheSameOnEveryVariety(Variety variety) {
		String path = "/orders/" + ZerodhaOrders.path(variety);
		OrderRequest request = valid(variety);
		kite.stubFor(post(path).willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/json")
				.withBody(ZerodhaContractTest.error("TokenException", "Token is invalid or has expired."))));

		assertThat(place(request)).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.category()).isEqualTo(ErrorCategory.SESSION_EXPIRED));

		kite.stubFor(post(path).willReturn(aResponse().withStatus(429).withHeader("Content-Type", "application/json")
				.withBody(ZerodhaContractTest.error("NetworkException", "Too many requests"))));

		assertThat(place(request)).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.category()).isEqualTo(ErrorCategory.RATE_LIMITED));
		kite.verify(2, postRequestedFor(urlEqualTo(path)));
	}

	static OrderRequest valid(Variety variety) {
		return switch (variety) {
			case REGULAR, AMO -> order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 10, "1500", null,
					options(variety, Product.CNC, Validity.DAY));
			case ICEBERG -> order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, 100, "1500", null,
					new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 2));
			case GTT -> throw new IllegalArgumentException("a GTT is placed with placeGtt, not as an order");
		};
	}

	// ---------------------------------------------------------------- cancel

	@ParameterizedTest(name = "{0} ({1}) at {2}")
	@CsvSource(nullValues = "null", value = {
			"REGULAR, OPEN,                /orders/regular/",
			"AMO,     AMO REQ RECEIVED,    /orders/amo/",
			"AMO,     null,                /orders/amo/",
			"AMO,     OPEN,                /orders/regular/",
			"AMO,     TRIGGER PENDING,     /orders/regular/",
			"ICEBERG, OPEN,                /orders/iceberg/" })
	void anOrderIsCancelledUnderItsVarietyAndAnAmoAtTheExchangeAsRegular(Variety variety, String status, String path) {
		assertThat(broker.orders().cancel(new CancelRequest(USER, "151220000000000", variety, status)))
				.isEqualTo(new SendResult.Accepted("151220000000000"));

		kite.verify(1, deleteRequestedFor(urlEqualTo(path + "151220000000000")));
		assertThat(kite.getAllServeEvents()).hasSize(1);
	}
}
