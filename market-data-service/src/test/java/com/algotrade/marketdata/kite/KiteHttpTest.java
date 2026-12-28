package com.algotrade.marketdata.kite;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.security.brokersession.BrokerSession;

/** Kite's REST API as the contract says: headers, query parameters, answers and refusals. */
class KiteHttpTest {

	static final BrokerSession SESSION = new BrokerSession("apikey", "access");

	WireMockServer kite;
	KiteHttp http;

	@BeforeEach
	void start() {
		kite = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		kite.start();
		http = new KiteHttp(new MarketDataProperties.Kite(true, URI.create(kite.baseUrl()), URI.create("wss://x"),
				Duration.ofSeconds(2), Duration.ofSeconds(2), 3000, 3, 1, Duration.ofSeconds(10)));
	}

	@AfterEach
	void stop() {
		kite.stop();
	}

	@Test
	void aQuoteNamesEachInstrumentOnceWithTheSessionsToken() {
		kite.stubFor(get(urlPathEqualTo("/quote")).willReturn(aResponse().withStatus(200)
				.withBody("{\"status\":\"success\",\"data\":{\"NSE:M&M\":{\"last_price\":3000.5}}}")));
		JsonNode data = http.quote(SESSION, List.of("NSE:M&M", "NSE:NIFTY 50"));
		assertThat(data.path("NSE:M&M").path("last_price").asDouble()).isEqualTo(3000.5);
		kite.verify(getRequestedFor(urlPathEqualTo("/quote"))
				.withHeader("Authorization", equalTo("token apikey:access"))
				.withHeader("X-Kite-Version", equalTo("3"))
				.withQueryParam("i", equalTo("NSE:M&M"))
				.withQueryParam("i", equalTo("NSE:NIFTY 50")));
	}

	@Test
	void historicalCandlesAskForTheRangeAndOpenInterest() {
		kite.stubFor(get(urlPathEqualTo("/instruments/historical/408065/5minute")).willReturn(aResponse().withStatus(200)
				.withBody("{\"status\":\"success\",\"data\":{\"candles\":[[\"2026-12-22T09:15:00+0530\",1,2,0.5,1.5,100]]}}")));
		JsonNode data = http.historical(SESSION, 408065, "5minute", "2026-12-22 00:00:00", "2026-12-22 23:59:59", false, true);
		assertThat(data.path("candles")).hasSize(1);
		kite.verify(getRequestedFor(urlPathEqualTo("/instruments/historical/408065/5minute"))
				.withQueryParam("from", equalTo("2026-12-22 00:00:00"))
				.withQueryParam("to", equalTo("2026-12-22 23:59:59"))
				.withQueryParam("continuous", equalTo("0"))
				.withQueryParam("oi", equalTo("1")));
	}

	@Test
	void theInstrumentListIsReadGzippedOrPlain() throws Exception {
		ByteArrayOutputStream zipped = new ByteArrayOutputStream();
		try (GZIPOutputStream gz = new GZIPOutputStream(zipped)) {
			gz.write("instrument_token\n1\n".getBytes(StandardCharsets.UTF_8));
		}
		kite.stubFor(get(urlPathEqualTo("/instruments")).willReturn(aResponse().withStatus(200).withBody(zipped.toByteArray())));
		AtomicReference<String> read = new AtomicReference<>();
		http.instruments(SESSION, body -> read.set(new String(body.readAllBytes(), StandardCharsets.UTF_8)));
		assertThat(read.get()).isEqualTo("instrument_token\n1\n");
	}

	@Test
	void refusalsBecomeReasons() {
		kite.stubFor(get(urlPathEqualTo("/quote")).willReturn(aResponse().withStatus(403)
				.withBody("{\"status\":\"error\",\"message\":\"Incorrect `api_key` or `access_token`.\",\"error_type\":\"TokenException\"}")));
		assertThatThrownBy(() -> http.quote(SESSION, List.of("NSE:INFY"))).isInstanceOf(MarketDataException.class)
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(Reason.NOT_LOGGED_IN);
		kite.stubFor(get(urlPathEqualTo("/quote")).willReturn(aResponse().withStatus(429)
				.withBody("{\"status\":\"error\",\"message\":\"Too many requests\",\"error_type\":\"NetworkException\"}")));
		assertThatThrownBy(() -> http.quote(SESSION, List.of("NSE:INFY")))
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(Reason.RATE_LIMITED);
		kite.stubFor(get(urlPathEqualTo("/quote")).willReturn(aResponse().withStatus(400)
				.withBody("{\"status\":\"error\",\"message\":\"invalid interval\",\"error_type\":\"InputException\"}")));
		assertThatThrownBy(() -> http.quote(SESSION, List.of("NSE:INFY")))
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(Reason.INVALID);
		kite.stubFor(get(urlPathEqualTo("/quote")).willReturn(aResponse().withStatus(502).withBody("<html>bad gateway</html>")));
		assertThatThrownBy(() -> http.quote(SESSION, List.of("NSE:INFY")))
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(Reason.UNAVAILABLE);
	}

	@Test
	void noAnswerIsUnavailable() {
		kite.stop();
		assertThatThrownBy(() -> http.quote(SESSION, List.of("NSE:INFY")))
				.extracting(e -> ((MarketDataException) e).reason()).isEqualTo(Reason.UNAVAILABLE);
	}
}
