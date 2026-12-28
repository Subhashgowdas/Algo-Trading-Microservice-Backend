package com.algotrade.orderservice.broker.http;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.algotrade.orderservice.broker.http.BrokerRoute.Reply;

/** Sending a {@link BrokerRequest} over HTTP, the same on every {@link BrokerRoute}. */
final class BrokerExchange {

	/** Reads an answer that arrived whole. */
	@FunctionalInterface
	interface AnswerReader {
		Reply read(int status, HttpHeaders headers, String body);
	}

	private BrokerExchange() {}

	/**
	 * Sends it once.
	 *
	 * @throws RestClientException when no answer came (timeout, reset, no connection)
	 */
	static Reply send(RestClient rest, BrokerRequest request, Consumer<HttpHeaders> headers, AnswerReader reader) {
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

	/** No answer came: the broker may have acted on it. */
	static Reply noAnswer(RestClientException e) {
		Throwable cause = e.getMostSpecificCause();
		return new Reply.NoAnswer(cause.getClass().getSimpleName() + ": " + cause.getMessage());
	}
}
