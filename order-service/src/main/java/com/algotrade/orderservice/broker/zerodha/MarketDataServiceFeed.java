package com.algotrade.orderservice.broker.zerodha;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import com.algotrade.orderservice.broker.BrokerDataException;
import com.algotrade.orderservice.broker.BrokerDataException.Reason;

import tools.jackson.databind.JsonNode;

/**
 * Zerodha prices from market-data-service ({@code GET /internal/v1/quotes?userId=&i=&mode=}, with the service
 * key): read with the user's own Zerodha login there, from its Kite ticker when the instrument is streamed,
 * which asking keeps it. Its 409 {@code BROKER_LOGIN_NEEDED} is NOT_LOGGED_IN here; anything else that is not
 * an answer is UNAVAILABLE.
 */
public class MarketDataServiceFeed implements PriceFeed {

	private final RestClient rest;
	private final Clock clock;

	public MarketDataServiceFeed(MarketDataServiceProperties properties, BrokerServiceProperties keys, Clock clock) {
		if (!keys.hasKey()) {
			throw new IllegalStateException("Prices from market-data-service need INTERNAL_API_KEY (at least 32"
					+ " characters, the same value there)");
		}
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(properties.timeout()).build());
		factory.setReadTimeout(properties.timeout());
		this.rest = RestClient.builder()
				.baseUrl(properties.url().toString())
				.requestFactory(factory)
				.defaultHeader("X-Internal-Key", keys.internalApiKey().trim())
				.build();
		this.clock = clock;
	}

	@Override
	public Map<String, FeedQuote> quotes(long userId, Collection<String> instruments, String mode) {
		Map<String, FeedQuote> out = new LinkedHashMap<>();
		if (instruments.isEmpty()) {
			return out;
		}
		JsonNode body;
		try {
			body = rest.get()
					.uri(b -> uri(b, userId, instruments, mode))
					.exchange((request, response) -> {
						int status = response.getStatusCode().value();
						JsonNode json = status == 204 ? null : response.bodyTo(JsonNode.class);
						if (status == 409 && json != null && "BROKER_LOGIN_NEEDED".equals(json.path("code").asString(""))) {
							throw new BrokerDataException(Reason.NOT_LOGGED_IN, json.path("detail").asString(
									"Log in to Zerodha today for live prices."));
						}
						if (status < 200 || status > 299 || json == null) {
							throw new BrokerDataException(Reason.UNAVAILABLE, "market-data-service answered HTTP " + status
									+ (json == null ? "" : " " + json.path("code").asString("")) + ".");
						}
						return json;
					});
		} catch (RestClientException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "market-data-service did not answer.");
		}
		Instant now = clock.instant();
		for (JsonNode q : body.path("quotes")) {
			String instrument = q.path("instrument").asString("");
			BigDecimal last = positive(q.path("lastPrice"));
			if (instrument.isEmpty() || last == null) {
				continue;
			}
			Instant at = now;
			if (q.path("at").isString()) {
				try {
					Instant given = Instant.parse(q.path("at").asString());
					at = given.isAfter(now) ? now : given;
				} catch (RuntimeException e) {
					// keep now
				}
			}
			out.put(instrument, new FeedQuote(instrument, last, positive(q.path("close")), at));
		}
		return out;
	}

	private static java.net.URI uri(UriBuilder b, long userId, Collection<String> instruments, String mode) {
		// each name a template variable, so spaces and colons ("NSE:NIFTY 50") are encoded once, properly
		UriBuilder u = b.path("/internal/v1/quotes").queryParam("userId", userId).queryParam("mode", mode);
		Map<String, Object> vars = new LinkedHashMap<>();
		int k = 0;
		for (String i : instruments) {
			u = u.queryParam("i", "{i" + k + "}");
			vars.put("i" + k, i);
			k++;
		}
		return u.build(vars);
	}

	private static BigDecimal positive(JsonNode node) {
		if (!node.isNumber()) {
			return null;
		}
		BigDecimal value = new BigDecimal(node.asString());
		return value.signum() > 0 ? value : null;
	}
}
