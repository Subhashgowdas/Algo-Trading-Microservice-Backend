package com.algotrade.orderservice.support;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.github.tomakehurst.wiremock.WireMockServer;

/** WireMock helpers for the broker tests. */
public final class WireMocks {

	private WireMocks() {}

	/**
	 * Takes a fresh server's slow first request (a second or more on a cold JVM), so tests with
	 * short timeouts measure the adapter, not WireMock starting up.
	 */
	public static void warmUp(WireMockServer server) {
		try (HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
			http.send(HttpRequest.newBuilder(URI.create(server.baseUrl() + "/__warm-up")).timeout(Duration.ofSeconds(10))
					.build(), HttpResponse.BodyHandlers.discarding());
		} catch (Exception e) {
			throw new IllegalStateException("WireMock did not answer", e);
		}
	}
}
