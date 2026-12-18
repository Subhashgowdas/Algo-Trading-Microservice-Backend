package com.algotrade.orderservice.broker.zerodha;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Kite Connect v3 over HTTP: one call, one answer, never a retry. Every outcome is one of three
 * {@link Reply} kinds, so the adapter decides what each means for an order; nothing is thrown.
 * <p>
 * Kite answers {@code {"status":"success","data":...}} or
 * {@code {"status":"error","message":...,"error_type":...}} (see kite.trade/docs/connect/v3/exceptions).
 */
class KiteClient {

	/** What Kite said, or that it said nothing we can trust. */
	sealed interface Reply {

		/** {@code status: success}; {@code data} as Kite sent it. */
		record Ok(JsonNode data) implements Reply {}

		/** Kite answered with an error: {@code errorType} is Kite's exception name, null if none was given. */
		record Failed(int httpStatus, String errorType, String message) implements Reply {}

		/** Timeout, reset connection, or an answer that cannot be read: the request may have been acted on. */
		record NoAnswer(String detail) implements Reply {}
	}

	private static final int MAX_MESSAGE = 300;

	private final RestClient rest;
	private final JsonMapper json = JsonMapper.builder().build();

	KiteClient(ZerodhaProperties properties) {
		HttpClient http = HttpClient.newBuilder()
				.connectTimeout(properties.connectTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(properties.readTimeout());
		this.rest = RestClient.builder()
				.baseUrl(properties.baseUrl().toString())
				.requestFactory(factory)
				.defaultHeader("X-Kite-Version", "3")
				.build();
	}

	Reply post(KiteSession session, String path, MultiValueMap<String, String> form) {
		return call(session, HttpMethod.POST, path, form);
	}

	Reply delete(KiteSession session, String path) {
		return call(session, HttpMethod.DELETE, path, null);
	}

	Reply get(KiteSession session, String path) {
		return call(session, HttpMethod.GET, path, null);
	}

	/** A GET with one query parameter, its value fully encoded (a symbol like NSE:M&M stays one value). */
	Reply get(KiteSession session, String path, String name, String value) {
		try {
			return rest.get()
					.uri(b -> b.path(path).queryParam(name, "{value}").build(value))
					.header(HttpHeaders.AUTHORIZATION, session.authorization())
					.exchange((req, res) -> {
						try (InputStream body = res.getBody()) {
							return read(res.getStatusCode().value(), new String(body.readAllBytes(), StandardCharsets.UTF_8));
						} catch (IOException e) {
							return new Reply.NoAnswer("answer cut off: " + e.getMessage());
						}
					}, true);
		} catch (RestClientException e) {
			Throwable cause = e.getMostSpecificCause();
			return new Reply.NoAnswer(cause.getClass().getSimpleName() + ": " + cause.getMessage());
		}
	}

	private Reply call(KiteSession session, HttpMethod method, String path, MultiValueMap<String, String> form) {
		try {
			RestClient.RequestBodySpec request = rest.method(method)
					.uri(path)
					.header(HttpHeaders.AUTHORIZATION, session.authorization());
			if (form != null) {
				request.contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form);
			}
			return request.exchange((req, res) -> {
				try (InputStream body = res.getBody()) {
					return read(res.getStatusCode().value(), new String(body.readAllBytes(), StandardCharsets.UTF_8));
				} catch (IOException e) {
					return new Reply.NoAnswer("answer cut off: " + e.getMessage());
				}
			}, true);
		} catch (RestClientException e) {
			// Connect or read timeout, reset connection: Kite may have acted on it.
			Throwable cause = e.getMostSpecificCause();
			return new Reply.NoAnswer(cause.getClass().getSimpleName() + ": " + cause.getMessage());
		}
	}

	private Reply read(int status, String body) {
		JsonNode root;
		try {
			root = json.readTree(body);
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
