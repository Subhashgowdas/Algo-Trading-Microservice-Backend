package com.algotrade.orderservice.fyers;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;

import com.algotrade.orderservice.broker.Broker;
import com.algotrade.orderservice.instruments.InstrumentCatalog;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.support.TestBrokers;
import com.algotrade.orderservice.support.WireMocks;
import com.algotrade.security.brokersession.BrokerSession;
import com.algotrade.security.brokersession.BrokerSessions;

/** A simulated Fyers for the adapter's tests, with answers in the shapes its documentation shows. */
final class FyersApi {

	static final long USER = 7;
	static final BrokerSession SESSION = new BrokerSession("APPID-200", "fyers_token");
	/** What the instrument list calls these; anything else is not on it. */
	private static final Map<String, String> LISTED = Map.of("NSE:INFY", "NSE:INFY-EQ", "NSE:BAJAJ-AUTO",
			"NSE:BAJAJ-AUTO-EQ", "BSE:INFY", "BSE:INFY-A", "NSE:M&M", "NSE:M&M-EQ");

	final WireMockServer server = new WireMockServer(wireMockConfig().dynamicPort());
	final Set<Long> loggedOut = new HashSet<>();
	final Set<Long> forgotten = new HashSet<>();
	final BrokerSessions sessions = new BrokerSessions() {
		@Override
		public Optional<BrokerSession> find(long userId) {
			return loggedOut.contains(userId) ? Optional.empty() : Optional.of(SESSION);
		}

		@Override
		public void forget(long userId) {
			forgotten.add(userId);
		}
	};

	FyersApi() {
		server.start();
		WireMocks.warmUp(server);
	}

	void reset() {
		server.resetAll();
		loggedOut.clear();
		forgotten.clear();
		orders("");
	}

	Broker broker(Clock clock) {
		return fyers(clock, catalog()).broker();
	}

	FyersBroker fyers(Clock clock, InstrumentCatalog catalog) {
		return new FyersBroker(new FyersProperties(true, URI.create(server.baseUrl()), "CNC", Duration.ofSeconds(1),
				Duration.ofMillis(800), new FyersProperties.Stream(URI.create("wss://socket.fyers.test/trade/v3"),
						Duration.ofSeconds(30))), sessions, TestBrokers.NO_PRICES, catalog, clock);
	}

	static InstrumentCatalog catalog() {
		InstrumentCatalog catalog = mock(InstrumentCatalog.class);
		ListStatus list = new ListStatus("FYERS", Instant.now(), LISTED.size(), true, false, null);
		when(catalog.find(any(), any(), any())).thenReturn(new InstrumentCatalog.Found(null, list));
		LISTED.forEach((ours, theirs) -> when(catalog.find(any(), eq("FYERS"), eq(ours))).thenReturn(
				new InstrumentCatalog.Found(new InstrumentView(ours, ours.substring(0, 3), ours.substring(4), ours, "EQ", "NSE",
						null, null, new BigDecimal("0.05"), 1, null, null, null, null, theirs, null, null), list)));
		return catalog;
	}

	void on(String method, String url, ResponseDefinitionBuilder answer) {
		server.stubFor(com.github.tomakehurst.wiremock.client.WireMock.request(method, urlEqualTo(url)).willReturn(answer));
	}

	void everything(ResponseDefinitionBuilder answer) {
		server.stubFor(any(com.github.tomakehurst.wiremock.client.WireMock.anyUrl()).willReturn(answer));
	}

	void orders(String orders) {
		on("GET", "/orders", okJson("{\"s\":\"ok\",\"code\":200,\"message\":\"\",\"orderBook\":[" + orders + "]}"));
	}

	void gtts(String gtts) {
		on("GET", "/gtt/orders", okJson("{\"s\":\"ok\",\"code\":200,\"message\":\"\",\"orderBook\":[" + gtts + "]}"));
	}

	/** {@code {"s":"ok","code":…,"id":…}}, how Fyers answers an order, a change or a cancel. */
	static ResponseDefinitionBuilder done(int code, String id) {
		return okJson("{\"s\":\"ok\",\"code\":" + code + ",\"message\":\"done\",\"id\":\"" + id + "\"}");
	}

	static ResponseDefinitionBuilder refused(int status, int code, String message) {
		return com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(status)
				.withHeader("Content-Type", "application/json")
				.withBody("{\"s\":\"error\",\"code\":" + code + ",\"message\":\"" + message + "\"}");
	}

	/** One order of the order book, for 10 INFY. */
	static String order(String id, String tag, int status, int filled, String average) {
		return """
				{"clientId":"XX1","exchange":10,"segment":10,"id":"%s","offlineOrder":false,"source":"ITS","status":%d,
				 "type":1,"limitPrice":1495,"productType":"CNC","qty":10,"remainingQuantity":%d,"symbol":"NSE:INFY-EQ",
				 "orderDateTime":"02-Dec-2026 13:01:42","side":1,"orderValidity":"DAY","stopPrice":0,"tradedPrice":%s,
				 "filledQty":%d,"exchOrdId":"11","message":"","orderTag":"%s"}""".formatted(id, status, 10 - filled, average,
				filled, tag);
	}
}
