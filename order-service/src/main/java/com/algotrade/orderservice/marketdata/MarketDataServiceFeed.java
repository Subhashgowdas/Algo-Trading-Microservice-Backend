package com.algotrade.orderservice.marketdata;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;
import tools.jackson.databind.JsonNode;

import com.algotrade.orderservice.broker.BrokerProfile;
import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.broker.model.SettlementPrice;

/**
 * One broker's prices from market-data-service ({@code GET /internal/v1/quotes?userId=&broker=&i=&mode=}, with
 * the service key): read with the user's own login to that broker there, from its ticker when the instrument is
 * streamed, which asking keeps it. The verified closes expired contracts settle at come from {@code GET /internal/v1/settlement-prices}.
 * Its 409 {@code BROKER_LOGIN_NEEDED} is NOT_LOGGED_IN here; anything else that is not an answer is
 * UNAVAILABLE (a 400 or 404 with the service's own reason).
 */
public class MarketDataServiceFeed implements PriceFeed {

	private final String brokerCode;
	private final RestClient rest;
	private final Clock clock;

	/** @param brokerCode the broker whose prices these are, e.g. for an account there */
	public MarketDataServiceFeed(String brokerCode, MarketDataServiceProperties properties, Clock clock) {
		this.brokerCode = brokerCode;
		this.rest = properties.client("Prices");
		this.clock = clock;
	}

	@Override
	public Map<String, FeedQuote> quotes(long userId, Collection<String> instruments, String mode) {
		Map<String, FeedQuote> out = new LinkedHashMap<>();
		if (instruments.isEmpty()) {
			return out;
		}
		JsonNode body = read(b -> uri(b, userId, instruments, mode));
		Instant now = clock.instant();
		for (JsonNode q : body.path("quotes")) {
			String instrument = q.path("instrument").asString("");
			BigDecimal last = positive(q.path("lastPrice"));
			if (instrument.isEmpty() || last == null) {
				continue;
			}
			Instant at = now;
			String known = q.path("asOf").asString(q.path("at").asString(""));
			if (!known.isEmpty()) {
				try {
					Instant given = Instant.parse(known);
					at = given.isAfter(now) ? now : given;
				} catch (RuntimeException e) {
					// keep now
				}
			}
			out.put(instrument, new FeedQuote(instrument, last, positive(q.path("close")), at));
		}
		return out;
	}

	@Override
	public Optional<SettlementPrice> settlementPrice(long userId, String spot, LocalDate day) {
		JsonNode body = read(b -> b.path("/internal/v1/settlement-prices").queryParam("userId", userId)
				.queryParam("broker", brokerCode)
				.queryParam("instrument", "{instrument}").queryParam("day", day.toString())
				.build(Map.of("instrument", spot)));
		if (!body.path("known").asBoolean(false)) {
			return Optional.empty();
		}
		BigDecimal price = body.path("price").isNumber() ? new BigDecimal(body.path("price").asString()) : null;
		if (price == null || price.signum() <= 0) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "market-data-service gave no settlement price.");
		}
		return Optional.of(new SettlementPrice(body.path("instrument").asString(spot), price,
				body.path("verified").asBoolean(false), body.path("source").asString(null)));
	}

	/** One GET; a refusal the service explains (400, 404) is UNAVAILABLE with its reason. */
	private JsonNode read(Function<UriBuilder, URI> uri) {
		try {
			return rest.get().uri(uri).exchange((request, response) -> {
				int status = response.getStatusCode().value();
				JsonNode json = status == 204 ? null : response.bodyTo(JsonNode.class);
				if (status == 409 && json != null && "BROKER_LOGIN_NEEDED".equals(json.path("code").asString(""))) {
					throw new BrokerDataException(Reason.NOT_LOGGED_IN, json.path("detail").asString(
							"Log in to " + BrokerProfile.name(brokerCode) + " today for live prices."));
				}
				if ((status == 400 || status == 404) && json != null && json.path("detail").isString()) {
					throw new BrokerDataException(Reason.UNAVAILABLE, json.path("detail").asString());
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
	}

	private URI uri(UriBuilder b, long userId, Collection<String> instruments, String mode) {
		// each name a template variable, so spaces and colons ("NSE:NIFTY 50") are encoded once, properly
		UriBuilder u = b.path("/internal/v1/quotes").queryParam("userId", userId).queryParam("broker", brokerCode)
				.queryParam("mode", mode);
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
