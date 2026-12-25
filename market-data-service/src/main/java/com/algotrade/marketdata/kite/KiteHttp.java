package com.algotrade.marketdata.kite;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.kite.MarketDataException.Reason;
import com.algotrade.security.brokersession.BrokerSession;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kite Connect v3 REST, read-only: the instrument list, quotes and historical candles. Kite answers
 * {@code {"status":"success","data":...}} or {@code {"status":"error","message":...,"error_type":...}}.
 * Every refusal becomes a {@link MarketDataException}; a refused session (TokenException) is
 * NOT_LOGGED_IN, and the caller forgets it.
 */
public class KiteHttp {

	/** Reads a file Kite sends (not JSON), as it arrives. */
	@FunctionalInterface
	public interface BodyReader {
		void read(InputStream body) throws IOException;
	}

	private static final String AUTHORIZATION = "token {apiKey}:{accessToken}";
	private static final int MAX_MESSAGE = 300;

	private final RestClient rest;
	private final JsonMapper json = JsonMapper.builder().build();

	public KiteHttp(MarketDataProperties.Kite properties) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(properties.connectTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(properties.readTimeout());
		this.rest = RestClient.builder()
				.baseUrl(properties.apiUrl().toString())
				.requestFactory(factory)
				.defaultHeader("X-Kite-Version", "3")
				.build();
	}

	/** {@code GET /instruments}: the CSV (usually gzipped) goes to {@code reader}. */
	public void instruments(BrokerSession session, BodyReader reader) {
		try {
			rest.get()
					.uri("/instruments")
					.header(HttpHeaders.AUTHORIZATION, session.authorization(AUTHORIZATION))
					.header(HttpHeaders.ACCEPT_ENCODING, "gzip")
					.exchange((req, res) -> {
						int status = res.getStatusCode().value();
						try (InputStream body = res.getBody()) {
							if (status < 200 || status >= 300) {
								data(status, new String(body.readAllBytes(), StandardCharsets.UTF_8));
								return null;
							}
							reader.read(decoded(body));
							return null;
						} catch (IOException | IllegalArgumentException e) {
							throw new MarketDataException(Reason.UNAVAILABLE,
									"Kite's instrument list could not be read: " + e.getMessage());
						}
					}, true);
		} catch (RestClientException e) {
			throw noAnswer(e);
		}
	}

	/** {@code GET /quote?i=...} for at most 500 names (EXCHANGE:SYMBOL): Kite's {@code data} object. */
	public JsonNode quote(BrokerSession session, List<String> names) {
		if (names.size() > 500) {
			throw new IllegalArgumentException("Kite quotes at most 500 instruments a call");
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
		try {
			return rest.get()
					.uri(uri)
					.header(HttpHeaders.AUTHORIZATION, session.authorization(AUTHORIZATION))
					.exchange((req, res) -> {
						try (InputStream body = res.getBody()) {
							return data(res.getStatusCode().value(), new String(body.readAllBytes(), StandardCharsets.UTF_8));
						} catch (IOException e) {
							throw new MarketDataException(Reason.UNAVAILABLE, "Kite's answer was cut off: " + e.getMessage());
						}
					}, true);
		} catch (RestClientException e) {
			throw noAnswer(e);
		}
	}

	private JsonNode data(int status, String body) {
		JsonNode root;
		try {
			root = json.readTree(body);
		} catch (JacksonException e) {
			root = null;
		}
		if (status >= 200 && status < 300 && root != null && "success".equals(text(root.path("status")))) {
			return root.path("data");
		}
		String type = root == null ? null : text(root.path("error_type"));
		String message = root == null ? null : text(root.path("message"));
		message = message == null ? "HTTP " + status : shorten(message);
		if ("TokenException".equals(type) || status == 403) {
			throw new MarketDataException(Reason.NOT_LOGGED_IN,
					"The Zerodha login has expired or has no data permission: log in to Zerodha again (" + message + ").");
		}
		if (status == 429) {
			throw new MarketDataException(Reason.RATE_LIMITED, "Kite says too many requests; try again in a few seconds.");
		}
		if ("InputException".equals(type) || status == 400) {
			throw MarketDataException.invalid("Kite refused the request: " + message);
		}
		throw new MarketDataException(Reason.UNAVAILABLE, "Kite did not give the data: " + message);
	}

	private static MarketDataException noAnswer(RestClientException e) {
		if (e.getCause() instanceof MarketDataException m) {
			return m;
		}
		Throwable cause = e.getMostSpecificCause();
		if (cause instanceof MarketDataException m) {
			return m;
		}
		return new MarketDataException(Reason.UNAVAILABLE,
				"Kite did not answer (" + cause.getClass().getSimpleName() + ").");
	}

	/** Unzips a gzipped body (by its first two bytes, whatever the headers say). */
	private static InputStream decoded(InputStream body) throws IOException {
		BufferedInputStream in = new BufferedInputStream(body, 1 << 16);
		in.mark(2);
		int first = in.read();
		int second = in.read();
		in.reset();
		return first == 0x1f && second == 0x8b ? new GZIPInputStream(in, 1 << 16) : in;
	}

	public static String text(JsonNode node) {
		return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
	}

	private static String shorten(String message) {
		return message.length() <= MAX_MESSAGE ? message : message.substring(0, MAX_MESSAGE) + "…";
	}
}
