package com.algotrade.orderservice.zerodha;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.orderservice.zerodha.KiteRoute.Reply;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kite Connect v3 over HTTP, the same on every {@link KiteRoute}: sending a {@link KiteRequest} and
 * reading Kite's answer, {@code {"status":"success","data":...}} or
 * {@code {"status":"error","message":...,"error_type":...}} (kite.trade/docs/connect/v3/exceptions).
 */
final class KiteClient {

	/** Reads an answer that arrived whole. */
	@FunctionalInterface
	interface AnswerReader {
		Reply read(int status, HttpHeaders headers, String body);
	}

	private static final int MAX_MESSAGE = 300;
	private static final JsonMapper JSON = JsonMapper.builder().build();

	private KiteClient() {}

	/**
	 * Sends it once.
	 *
	 * @throws RestClientException when no answer came (timeout, reset, no connection)
	 */
	static Reply exchange(RestClient rest, KiteRequest request, Consumer<HttpHeaders> headers, AnswerReader reader) {
		RestClient.RequestBodySpec spec = rest.method(request.method()).uri(request.path()).headers(headers);
		if (request.body() != null) {
			spec.contentType(request.type()).body(request.body());
		}
		return spec.exchange((req, res) -> {
			try (InputStream body = res.getBody()) {
				return reader.read(res.getStatusCode().value(), res.getHeaders(),
						new String(body.readAllBytes(), StandardCharsets.UTF_8));
			} catch (IOException e) {
				return new Reply.NoAnswer("answer cut off: " + e.getMessage());
			}
		}, true);
	}

	/** No answer came: Kite may have acted on it. */
	static Reply noAnswer(RestClientException e) {
		Throwable cause = e.getMostSpecificCause();
		return new Reply.NoAnswer(cause.getClass().getSimpleName() + ": " + cause.getMessage());
	}

	/** Kite's own answer. */
	static Reply answer(int status, String body) {
		JsonNode root;
		try {
			root = JSON.readTree(body);
		} catch (JacksonException e) {
			root = null;
		}
		boolean success = root != null && "success".equals(text(root.path("status")));
		if (status >= 200 && status < 300 && success) {
			return new Reply.Ok(root.path("data"));
		}
		if (root == null || !root.isObject()) {
			// Not Kite's JSON (a proxy's error page, a cut-off body). A 4xx is still a refusal.
			return status >= 400 && status < 500
					? new Reply.Failed(status, null, "HTTP " + status)
					: new Reply.NoAnswer("HTTP " + status + " with an answer that is not Kite's");
		}
		String message = text(root.path("message"));
		return new Reply.Failed(status, text(root.path("error_type")),
				message == null ? "HTTP " + status : shorten(message));
	}

	static String text(JsonNode node) {
		return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
	}

	private static String shorten(String message) {
		return message.length() <= MAX_MESSAGE ? message : message.substring(0, MAX_MESSAGE) + "…";
	}
}
