package com.algotrade.orderservice.marketdata;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.orderservice.broker.model.BrokerDataException;
import com.algotrade.orderservice.broker.model.BrokerDataException.Reason;
import com.algotrade.orderservice.instruments.InstrumentCatalog;
import com.algotrade.orderservice.instruments.InstrumentDtos.GroupView;
import com.algotrade.orderservice.instruments.InstrumentDtos.ListStatus;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchRequest;
import com.algotrade.orderservice.instruments.InstrumentDtos.SearchResult;

/**
 * The broker's instrument list from market-data-service ({@code /internal/v1/instruments/*}, with the
 * service key), which keeps it in memory and loads it with the named user's own login. A broker whose
 * list it does not have is refused there (400); that, and anything else that is not an answer, is
 * UNAVAILABLE here with its words.
 */
public class MarketDataInstruments implements InstrumentCatalog {

	private static final String PATH = "/internal/v1/instruments";
	/** A field or a kind market-data-service adds later is ignored, not an error. */
	private static final JsonMapper MAPPER = JsonMapper.builder()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
			.enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL).build();

	private final RestClient rest;

	public MarketDataInstruments(MarketDataServiceProperties properties) {
		this.rest = properties.client("Instrument lists");
	}

	@Override
	public SearchResult search(long userId, String brokerCode, SearchRequest request) {
		List<String> words = request.words();
		return get(b -> {
			UriBuilder u = b.path(PATH + "/search").queryParam("userId", userId).queryParam("broker", brokerCode)
					.queryParam("limit", request.limit());
			for (int k = 0; k < words.size(); k++) {
				u = u.queryParam("w", "{w" + k + "}");
			}
			if (request.exchange() != null) {
				u = u.queryParam("exchange", request.exchange());
			}
			if (!request.kinds().isEmpty()) {
				u = u.queryParam("kind", request.kinds());
			}
			if (request.group() != null) {
				u = u.queryParam("group", request.group());
			}
			return u.build(words.toArray());
		}, SearchResult.class);
	}

	@Override
	public List<GroupView> groups(String brokerCode) {
		return Arrays.asList(get(b -> b.path(PATH + "/groups").queryParam("broker", brokerCode).build(), GroupView[].class));
	}

	@Override
	public ListStatus status(long userId, String brokerCode) {
		return get(b -> b.path(PATH + "/status").queryParam("userId", userId).queryParam("broker", brokerCode).build(),
				ListStatus.class);
	}

	@Override
	public ListStatus refresh(long userId, String brokerCode) {
		try {
			return rest.post().uri(b -> b.path(PATH + "/refresh").queryParam("userId", userId)
					.queryParam("broker", brokerCode).build())
					.exchange((request, response) -> answer(response.getStatusCode().value(),
							response.bodyTo(JsonNode.class), ListStatus.class));
		} catch (RestClientException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "market-data-service did not answer.");
		}
	}

	@Override
	public Found find(Long userId, String brokerCode, String instrument) {
		return get(b -> {
			UriBuilder u = b.path(PATH + "/find").queryParam("i", "{i}").queryParam("broker", brokerCode);
			if (userId != null) {
				u = u.queryParam("userId", userId);
			}
			return u.build(instrument); // a template variable: "NSE:NIFTY 50" is encoded once, properly
		}, Found.class);
	}

	private <T> T get(Function<UriBuilder, URI> uri, Class<T> type) {
		try {
			return rest.get().uri(uri).exchange((request, response) -> answer(response.getStatusCode().value(),
					response.bodyTo(JsonNode.class), type));
		} catch (RestClientException e) {
			throw new BrokerDataException(Reason.UNAVAILABLE, "market-data-service did not answer.");
		}
	}

	private <T> T answer(int status, JsonNode json, Class<T> type) {
		if (status >= 200 && status <= 299 && json != null) {
			return MAPPER.treeToValue(json, type);
		}
		String detail = json == null ? "" : json.path("detail").asString("");
		throw new BrokerDataException(Reason.UNAVAILABLE, detail.isBlank()
				? "market-data-service answered HTTP " + status + "." : detail);
	}
}
