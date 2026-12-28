package com.algotrade.orderservice.fyers;

import static com.algotrade.orderservice.fyers.FyersApi.USER;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;

import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.algotrade.orderservice.broker.http.BrokerReadException;
import com.algotrade.orderservice.broker.model.BrokerOrderReport;
import com.algotrade.orderservice.broker.model.CancelRequest;
import com.algotrade.orderservice.broker.model.ErrorCategory;
import com.algotrade.orderservice.broker.model.ModifyRequest;
import com.algotrade.orderservice.broker.model.OrderOptions;
import com.algotrade.orderservice.broker.model.OrderRequest;
import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.broker.model.SendResult;
import com.algotrade.orderservice.broker.model.Validity;
import com.algotrade.orderservice.broker.model.Variety;
import com.algotrade.orderservice.broker.port.BrokerOrders;
import com.algotrade.orderservice.trading.OrderSide;
import com.algotrade.orderservice.trading.OrderStatus;
import com.algotrade.orderservice.trading.OrderType;

/** Orders as Fyers is sent them, and what each of its answers means. */
class FyersOrdersTest {

	static final String TAG = "ATABC123XYZ456";
	static final String SYNC = "/orders/sync";
	static FyersApi api;

	BrokerOrders orders;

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
		orders = api.broker(Clock.systemUTC()).orders();
	}

	static OrderRequest order(String instrument, OrderSide side, OrderType type, String limit, String trigger,
			OrderOptions options) {
		return new OrderRequest(USER, TAG, instrument, side, type, 10, limit == null ? null : new BigDecimal(limit),
				trigger == null ? null : new BigDecimal(trigger), options);
	}

	SendResult market() {
		return orders.place(order("NSE:INFY", OrderSide.BUY, OrderType.MARKET, null, null, OrderOptions.regular(Product.CNC)));
	}

	void sent(String json) {
		api.server.verify(1, postRequestedFor(urlEqualTo(SYNC)).withHeader("Authorization", equalTo("APPID-200:fyers_token"))
				.withRequestBody(equalToJson(json)));
	}

	// ---------------------------------------------------------------- placing

	@Test
	void aMarketOrderCarriesNoPriceAndOurTag() {
		api.on("POST", SYNC, FyersApi.done(1101, "808058117761"));

		assertThat(market()).isEqualTo(new SendResult.Accepted("808058117761"));
		sent("""
				{"symbol":"NSE:INFY-EQ","qty":10,"side":1,"productType":"CNC","type":2,"limitPrice":0,"stopPrice":0,
				 "disclosedQty":0,"validity":"DAY","offlineOrder":false,"orderTag":"ATABC123XYZ456"}""");
	}

	@Test
	void aStopLimitOnAnOptionGoesToTheExchangesOwnName() {
		api.on("POST", SYNC, FyersApi.done(1101, "1"));

		orders.place(order("NFO:NIFTY26D3124100CE", OrderSide.SELL, OrderType.SL, "95.50", "96.05",
				OrderOptions.regular(Product.NRML)));

		sent("""
				{"symbol":"NSE:NIFTY26D3124100CE","qty":10,"side":-1,"productType":"MARGIN","type":4,"limitPrice":95.5,
				 "stopPrice":96.05,"disclosedQty":0,"validity":"DAY","offlineOrder":false,"orderTag":"ATABC123XYZ456"}""");
	}

	@Test
	void anIntradayStopMarketAndAnOrderForTheNextSession() {
		api.on("POST", SYNC, FyersApi.done(1101, "1"));

		orders.place(order("NSE:M&M", OrderSide.SELL, OrderType.SL_M, null, "3050", OrderOptions.regular(Product.MIS)));
		sent("""
				{"symbol":"NSE:M&M-EQ","qty":10,"side":-1,"productType":"INTRADAY","type":3,"limitPrice":0,"stopPrice":3050,
				 "disclosedQty":0,"validity":"DAY","offlineOrder":false,"orderTag":"ATABC123XYZ456"}""");

		orders.place(order("BSE:INFY", OrderSide.BUY, OrderType.LIMIT, "1500", null,
				new OrderOptions(Variety.AMO, Product.MTF, Validity.IOC, null, 5, null)));
		sent("""
				{"symbol":"BSE:INFY-A","qty":10,"side":1,"productType":"MTF","type":1,"limitPrice":1500,"stopPrice":0,
				 "disclosedQty":5,"validity":"IOC","offlineOrder":true,"orderTag":"ATABC123XYZ456"}""");
	}

	@Test
	void whatFyersDoesNotTakeIsNotSent() {
		OrderOptions cnc = OrderOptions.regular(Product.CNC);
		OrderRequest[] wrong = {
				order("NFO:NIFTY26D3124100CE", OrderSide.SELL, OrderType.SL_M, null, "96", OrderOptions.regular(Product.NRML)),
				order("BSE:INFY", OrderSide.SELL, OrderType.SL_M, null, "1400", cnc),
				order("NFO:NIFTY26DECFUT", OrderSide.BUY, OrderType.MARKET, null, null, cnc),
				order("BCD:USDINR26DECFUT", OrderSide.BUY, OrderType.MARKET, null, null, OrderOptions.regular(Product.NRML)),
				order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, null, null, cnc),
				order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, "1500", null,
						new OrderOptions(Variety.ICEBERG, Product.CNC, Validity.DAY, null, null, 5)),
				order("NSE:INFY", OrderSide.BUY, OrderType.LIMIT, "1500", null,
						new OrderOptions(Variety.REGULAR, Product.CNC, Validity.TTL, 5, null, null)) };

		for (OrderRequest request : wrong) {
			assertThat(orders.place(request)).as(request.toString()).isInstanceOfSatisfying(SendResult.Rejected.class,
					r -> assertThat(r.message()).startsWith("Not sent: "));
		}
		api.server.verify(0, anyRequestedFor(anyUrl()));
	}

	// ---------------------------------------------------------------- answers

	@Test
	void madeButNotAcknowledgedIsUnknownNeverPlacedTwice() {
		api.on("POST", SYNC, FyersApi.done(201, "808058117761"));

		assertThat(market()).isInstanceOfSatisfying(SendResult.Unknown.class,
				u -> assertThat(u.detail()).contains("not acknowledged"));
		api.server.verify(1, postRequestedFor(urlEqualTo(SYNC)));
	}

	@ParameterizedTest
	@CsvSource({
			"400,  -99, RED:Margin Shortfall, REJECTED_BY_BROKER",
			"400,  -50, Please provide valid order parameters, REJECTED_BY_BROKER",
			"400, -300, Invalid symbol, REJECTED_BY_BROKER",
			"200,  -99, RED:Rule: Check circuit limit, REJECTED_BY_BROKER",
			"403,  -99, Permission denied, REJECTED_BY_BROKER",
			"401,  -16, Could not authenticate the user, SESSION_EXPIRED",
			"400,   -8, Your token has expired, SESSION_EXPIRED",
			"429, -429, API limit exceeded, RATE_LIMITED",
			"400, -360, API limit exceeded, RATE_LIMITED" })
	void aClearNoIsARefusalWithItsReason(int status, int code, String message, ErrorCategory category) {
		api.on("POST", SYNC, FyersApi.refused(status, code, message));

		assertThat(market()).isInstanceOfSatisfying(SendResult.Rejected.class,
				r -> assertThat(r.category()).isEqualTo(category));
	}

	@Test
	void anAnswerThatDecidesNothingIsUnknown() {
		api.on("POST", SYNC, FyersApi.refused(502, -99, "Something went wrong. Please contact support"));
		assertThat(market()).as("502").isInstanceOf(SendResult.Unknown.class);
		api.on("POST", SYNC, FyersApi.refused(200, -99, "Something went wrong. Please contact support"));
		assertThat(market()).as("its own failure under a refusal's code").isInstanceOf(SendResult.Unknown.class);
		api.on("POST", SYNC, aResponse().withStatus(200).withBody("<html>Gateway</html>"));
		assertThat(market()).as("not JSON").isInstanceOf(SendResult.Unknown.class);
		api.on("POST", SYNC, aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER));
		assertThat(market()).as("reset").isInstanceOf(SendResult.Unknown.class);
		api.on("POST", SYNC, FyersApi.done(1101, "1").withFixedDelay(1500));
		assertThat(market()).as("too slow").isInstanceOf(SendResult.Unknown.class);
	}

	@Test
	void aLoginFyersRefusesIsForgottenAndNoLoginSendsNothing() {
		api.on("POST", SYNC, FyersApi.refused(401, -17, "Invalid token"));
		market();
		assertThat(api.forgotten).containsExactly(USER);

		api.server.resetRequests();
		api.loggedOut.add(USER);
		assertThat(market()).isEqualTo(new SendResult.Rejected(ErrorCategory.SESSION_EXPIRED,
				"Not logged in to Fyers today: log in first."));
		api.server.verify(0, anyRequestedFor(anyUrl()));
	}

	// ---------------------------------------------------------------- changing and cancelling

	@Test
	void aChangeSendsTheTypeWithTheNewPrices() {
		api.on("PATCH", SYNC, FyersApi.done(1101, "808058117761"));

		assertThat(orders.modify(new ModifyRequest(USER, "808058117761", Variety.REGULAR, "PENDING", OrderType.SL, 10,
				new BigDecimal("1480"), new BigDecimal("1485")))).isEqualTo(new SendResult.Accepted("808058117761"));
		api.server.verify(1, patchRequestedFor(urlEqualTo(SYNC)).withRequestBody(equalToJson(
				"{\"id\":\"808058117761\",\"qty\":10,\"type\":4,\"limitPrice\":1480,\"stopPrice\":1485}")));
	}

	@Test
	void aCancelNamesTheOrderInItsPath() {
		api.on("DELETE", "/orders/808058117761/sync", FyersApi.done(1103, "808058117761"));

		assertThat(orders.cancel(new CancelRequest(USER, "808058117761", Variety.AMO, null)))
				.isEqualTo(new SendResult.Accepted("808058117761"));
		api.server.verify(1, deleteRequestedFor(urlEqualTo("/orders/808058117761/sync")));
		assertThat(orders.cancel(new CancelRequest(USER, "../funds", Variety.REGULAR, null)))
				.isInstanceOf(SendResult.Rejected.class);
	}

	// ---------------------------------------------------------------- the order book

	@Test
	void anOrderIsFoundByOurTagWhateverFyersPutsBeforeIt() {
		api.orders(FyersApi.order("1", "2:Untagged", 2, 10, "1490") + "," + FyersApi.order("2", "1:" + TAG, 2, 10, "1494.5"));

		BrokerOrderReport found = orders.findByTag(USER, TAG).orElseThrow();
		assertThat(found.brokerOrderId()).isEqualTo("2");
		assertThat(found.status()).isEqualTo(OrderStatus.FILLED);
		assertThat(found.fillPrice()).isEqualByComparingTo("1494.5");
		assertThat(found.limitPrice()).isEqualByComparingTo("1495");
		assertThat(found.triggerPrice()).isNull();
		assertThat(orders.findByTag(USER, "Untagged")).isEmpty();
		assertThat(orders.findByBrokerOrderId(USER, "1")).get().extracting(BrokerOrderReport::tag).isNull();
	}

	@ParameterizedTest
	@CsvSource({ "1,0,CANCELLED", "2,10,FILLED", "2,4,OPEN", "4,0,OPEN", "5,0,REJECTED", "6,0,OPEN", "7,0,CANCELLED" })
	void everyFyersStatusHasItsMeaning(int fyers, int filled, OrderStatus ours) {
		api.orders(FyersApi.order("1", "1:" + TAG, fyers, filled, "1494.5"));

		BrokerOrderReport found = orders.findByTag(USER, TAG).orElseThrow();
		assertThat(found.status()).isEqualTo(ours);
		assertThat(found.filledQuantity()).isEqualTo(filled);
	}

	@Test
	void anOrderBookThatCannotBeReadIsNotAnEmptyOne() {
		api.on("GET", "/orders", FyersApi.refused(500, -99, "down"));
		assertThatThrownBy(() -> orders.findByTag(USER, TAG)).isInstanceOf(BrokerReadException.class);
		api.on("GET", "/orders", aResponse().withStatus(200).withBody("{\"s\":\"ok\",\"code\":200}"));
		assertThatThrownBy(() -> orders.findByTag(USER, TAG)).isInstanceOf(BrokerReadException.class);
	}
}
