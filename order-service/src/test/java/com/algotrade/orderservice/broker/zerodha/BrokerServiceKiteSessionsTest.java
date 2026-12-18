package com.algotrade.orderservice.broker.zerodha;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.orderservice.support.MutableClock;
import com.github.tomakehurst.wiremock.WireMockServer;

/** Kite sessions read from broker-service's internal API (simulated). */
class BrokerServiceKiteSessionsTest {

	static final String KEY = "test-service-key-0123456789abcdefghijklmnop";
	static final String PATH = "/internal/v1/broker-sessions/ZERODHA/users/7";
	static WireMockServer brokerService;

	MutableClock clock = new MutableClock(Instant.parse("2026-12-17T04:00:00Z"), ZoneId.of("Asia/Kolkata"));
	BrokerServiceKiteSessions sessions;

	@BeforeAll
	static void start() {
		brokerService = new WireMockServer(wireMockConfig().dynamicPort());
		brokerService.start();
		// The first request to a fresh WireMock is slow; take it here, not in a test.
		new BrokerServiceKiteSessions(properties(brokerService.baseUrl(), KEY), Clock.systemUTC()).find(1);
	}

	@AfterAll
	static void stop() {
		brokerService.stop();
	}

	@BeforeEach
	void setUp() {
		brokerService.resetAll();
		sessions = new BrokerServiceKiteSessions(properties(brokerService.baseUrl(), KEY), clock);
	}

	static BrokerServiceProperties properties(String url, String key) {
		return new BrokerServiceProperties(URI.create(url), key, Duration.ofSeconds(3), Duration.ofSeconds(60));
	}

	static String session(String expiresAt) {
		return "{\"apiKey\":\"kite_api_key\",\"accessToken\":\"kite_access_token\",\"expiresAt\":"
				+ (expiresAt == null ? "null" : "\"" + expiresAt + "\"") + "}";
	}

	@Test
	void theSessionIsAskedForWithTheServiceKeyAndKeptForAMinute() {
		brokerService.stubFor(get(PATH).willReturn(okJson(session("2026-12-18T00:30:00Z"))));

		assertThat(sessions.find(7)).contains(new KiteSession("kite_api_key", "kite_access_token"));
		clock.advance(Duration.ofSeconds(59));
		assertThat(sessions.find(7)).isPresent();
		brokerService.verify(1, getRequestedFor(urlEqualTo(PATH)).withHeader("X-Internal-Key", equalTo(KEY)));

		clock.advance(Duration.ofSeconds(2));
		sessions.find(7);
		brokerService.verify(2, getRequestedFor(urlEqualTo(PATH)));
	}

	@Test
	void aRefusedSessionIsForgottenAtOnce() {
		brokerService.stubFor(get(PATH).willReturn(okJson(session(null))));
		sessions.find(7);

		sessions.forget(7);
		sessions.find(7);

		brokerService.verify(2, getRequestedFor(urlEqualTo(PATH)));
	}

	@Test
	void notLoggedInIsEmptyAndAskedAgainSoon() {
		brokerService.stubFor(get(PATH).willReturn(aResponse().withStatus(404)
				.withBody("{\"code\":\"NO_SESSION\"}")));

		assertThat(sessions.find(7)).isEmpty();
		assertThat(sessions.find(7)).isEmpty();
		brokerService.verify(1, getRequestedFor(urlEqualTo(PATH)));

		clock.advance(BrokerServiceKiteSessions.CACHE_MISSING.plusSeconds(1));
		sessions.find(7);
		brokerService.verify(2, getRequestedFor(urlEqualTo(PATH)));
	}

	@Test
	void anExpiredTokenIsNoSession() {
		brokerService.stubFor(get(PATH).willReturn(okJson(session("2026-12-17T03:59:00Z"))));
		assertThat(sessions.find(7)).isEmpty();
	}

	@Test
	void aSessionIsNotKeptPastItsExpiry() {
		brokerService.stubFor(get(PATH).willReturn(okJson(session("2026-12-17T04:00:30Z"))));
		sessions.find(7);

		clock.advance(Duration.ofSeconds(31));
		assertThat(sessions.find(7)).isEmpty();
		brokerService.verify(2, getRequestedFor(urlEqualTo(PATH)));
	}

	@Test
	void brokerServiceDownIsAnErrorNotNoSession() {
		brokerService.stubFor(get(PATH).willReturn(aResponse().withStatus(500)));
		assertThatThrownBy(() -> sessions.find(7)).isInstanceOf(KiteException.class).hasMessageContaining("500");

		brokerService.stubFor(get(PATH).willReturn(aResponse().withStatus(401).withBody("{\"code\":\"INTERNAL_KEY_INVALID\"}")));
		assertThatThrownBy(() -> sessions.find(7)).isInstanceOf(KiteException.class).hasMessageContaining("401");

		WireMockServer gone = new WireMockServer(wireMockConfig().dynamicPort());
		gone.start();
		BrokerServiceKiteSessions toNowhere = new BrokerServiceKiteSessions(properties(gone.baseUrl(), KEY), clock);
		gone.stop();
		assertThatThrownBy(() -> toNowhere.find(7)).isInstanceOf(KiteException.class);
	}

	@Test
	void withoutAServiceKeyItDoesNotStart() {
		assertThatThrownBy(() -> new BrokerServiceKiteSessions(properties(brokerService.baseUrl(), null), clock))
				.isInstanceOf(IllegalStateException.class).hasMessageContaining("INTERNAL_API_KEY");
		assertThatThrownBy(() -> new BrokerServiceKiteSessions(properties(brokerService.baseUrl(), "short"), clock))
				.isInstanceOf(IllegalStateException.class);
	}
}
