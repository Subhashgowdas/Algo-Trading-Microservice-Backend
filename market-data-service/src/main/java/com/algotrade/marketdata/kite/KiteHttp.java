package com.algotrade.marketdata.kite;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.http.HttpHeaders;
import org.springframework.web.util.UriBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.marketdata.broker.BrokerHttp;
import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.broker.MarketDataException.Reason;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.security.brokersession.BrokerSession;

/**
 * Kite Connect v3 REST, read-only: the instrument list, quotes and historical candles. Kite answers
 * {@code {"status":"success","data":...}} or {@code {"status":"error","message":...,"error_type":...}}.
 * Every refusal becomes a {@link MarketDataException}; a refused session (TokenException) is
 * NOT_LOGGED_IN, and the caller forgets it.
 */
public class KiteHttp {

	static final int QUOTES_PER_CALL = 500;
	private static final String AUTHORIZATION = "token {apiKey}:{accessToken}";

	private final BrokerHttp http;
	private final JsonMapper json = JsonMapper.builder().build();

	public KiteHttp(MarketDataProperties.Kite properties) {
		this.http = new BrokerHttp("Kite", properties.apiUrl(), properties.connectTimeout(), properties.readTimeout());
	}

	/** {@code GET /instruments}: the CSV (usually gzipped) goes to {@code reader}. */
	public void instruments(BrokerSession session, BrokerHttp.BodyReader reader) {
		BrokerHttp.Answer refused = http.download(b -> b.path("/instruments").build(), headers(session), "instrument list", reader);
		if (refused != null) {
			data(refused);
		}
	}

	/** {@code GET /quote?i=...} for at most 500 names (EXCHANGE:SYMBOL): Kite's {@code data} object. */
	public JsonNode quote(BrokerSession session, List<String> names) {
		if (names.size() > QUOTES_PER_CALL) {
			throw new IllegalArgumentException("Kite quotes at most " + QUOTES_PER_CALL + " instruments a call");
		}
		Object[] templates = new Object[names.size()];
		for (int i = 0; i < templates.length; i++) {
			templates[i] = "{v" + i + "}";
		}
		return get(b -> b.path("/quote").queryParam("i", templates).build(names.toArray()), session);
	}

	/**
	 * {@code GET /instruments/historical/{token}/{interval}?from=&to=&continuous=&oi=}: Kite's
	 * {@code data} object (with {@code candles}). {@code from} and {@code to} are
	 * {@code yyyy-MM-dd HH:mm:ss} in IST.
	 */
	public JsonNode historical(BrokerSession session, long token, String interval, String from, String to,
			boolean continuous, boolean oi) {
		return get(b -> b.path("/instruments/historical/{token}/{interval}")
				.queryParam("from", "{from}").queryParam("to", "{to}")
				.queryParam("continuous", continuous ? "1" : "0").queryParam("oi", oi ? "1" : "0")
				.build(Map.of("token", token, "interval", interval, "from", from, "to", to)), session);
	}

	private JsonNode get(Function<UriBuilder, URI> uri, BrokerSession session) {
		return data(http.get(uri, headers(session)));
	}

	private static Map<String, String> headers(BrokerSession session) {
		return Map.of("X-Kite-Version", "3", HttpHeaders.AUTHORIZATION, session.authorization(AUTHORIZATION));
	}

	private JsonNode data(BrokerHttp.Answer answer) {
		JsonNode root;
		try {
			root = json.readTree(answer.body());
		} catch (JacksonException e) {
			root = null;
		}
		if (answer.ok() && root != null && "success".equals(text(root.path("status")))) {
			return root.path("data");
		}
		String type = root == null ? null : text(root.path("error_type"));
		String message = root == null ? null : text(root.path("message"));
		message = message == null ? "HTTP " + answer.status() : BrokerHttp.shorten(message);
		if ("TokenException".equals(type) || answer.status() == 403) {
			throw new MarketDataException(Reason.NOT_LOGGED_IN,
					"The Zerodha login has expired or has no data permission: log in to Zerodha again (" + message + ").");
		}
		if (answer.status() == 429) {
			throw new MarketDataException(Reason.RATE_LIMITED, "Kite says too many requests; try again in a few seconds.");
		}
		if ("InputException".equals(type) || answer.status() == 400) {
			throw MarketDataException.invalid("Kite refused the request: " + message);
		}
		throw new MarketDataException(Reason.UNAVAILABLE, "Kite did not give the data: " + message);
	}

	static String text(JsonNode node) {
		return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
	}
}
