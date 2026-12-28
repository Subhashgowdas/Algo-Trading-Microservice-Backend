package com.algotrade.marketdata.broker;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;

import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import com.algotrade.marketdata.broker.MarketDataException.Reason;

/** GET requests to a broker: a broker that does not answer, or stops halfway, is UNAVAILABLE. */
public final class BrokerHttp {

	/** An answer as it came; what it means is the broker's adapter's to say. */
	public record Answer(int status, String body) {

		public boolean ok() {
			return status >= 200 && status < 300;
		}
	}

	/** Reads a file as it arrives. */
	@FunctionalInterface
	public interface BodyReader {
		void read(InputStream body) throws IOException;
	}

	private static final int MAX_MESSAGE = 300;

	private final String broker;
	private final RestClient rest;

	/** @param broker as the messages name it, e.g. Kite */
	public BrokerHttp(String broker, URI baseUrl, Duration connectTimeout, Duration readTimeout) {
		this.broker = broker;
		HttpClient http = HttpClient.newBuilder().connectTimeout(connectTimeout)
				.followRedirects(HttpClient.Redirect.NEVER).build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
		factory.setReadTimeout(readTimeout);
		this.rest = RestClient.builder().baseUrl(baseUrl.toString()).requestFactory(factory).build();
	}

	/** @throws MarketDataException UNAVAILABLE without an answer */
	public Answer get(Function<UriBuilder, URI> uri, Map<String, String> headers) {
		try {
			return rest.get().uri(uri).headers(h -> headers.forEach(h::set)).exchange((request, response) -> {
				try (InputStream body = response.getBody()) {
					return new Answer(response.getStatusCode().value(), new String(body.readAllBytes(), StandardCharsets.UTF_8));
				} catch (IOException e) {
					throw new MarketDataException(Reason.UNAVAILABLE, broker + "'s answer was cut off: " + e.getMessage());
				}
			}, true);
		} catch (RestClientException e) {
			throw noAnswer(e);
		}
	}

	/**
	 * A file (gzipped or not) to {@code reader}. @return the answer when it was refused, or null once it is read
	 *
	 * @throws MarketDataException UNAVAILABLE when it cannot be read
	 */
	public Answer download(Function<UriBuilder, URI> uri, Map<String, String> headers, String what, BodyReader reader) {
		try {
			return rest.get().uri(uri).headers(h -> headers.forEach(h::set)).header(HttpHeaders.ACCEPT_ENCODING, "gzip")
					.exchange((request, response) -> {
						int status = response.getStatusCode().value();
						try (InputStream body = response.getBody()) {
							if (status < 200 || status >= 300) {
								return new Answer(status, new String(body.readAllBytes(), StandardCharsets.UTF_8));
							}
							reader.read(unzipped(body));
							return null;
						} catch (IOException | IllegalArgumentException e) {
							throw new MarketDataException(Reason.UNAVAILABLE,
									broker + "'s " + what + " could not be read: " + e.getMessage());
						}
					}, true);
		} catch (RestClientException e) {
			throw noAnswer(e);
		}
	}

	/** A broker's message, never longer than a screen takes. */
	public static String shorten(String message) {
		return message.length() <= MAX_MESSAGE ? message : message.substring(0, MAX_MESSAGE) + "…";
	}

	private MarketDataException noAnswer(RestClientException e) {
		for (Throwable cause = e; cause != null && cause.getCause() != cause; cause = cause.getCause()) {
			if (cause instanceof MarketDataException known) {
				return known;
			}
		}
		return new MarketDataException(Reason.UNAVAILABLE,
				broker + " did not answer (" + e.getMostSpecificCause().getClass().getSimpleName() + ").");
	}

	/** Unzips a gzipped body (by its first two bytes, whatever the headers say). */
	private static InputStream unzipped(InputStream body) throws IOException {
		BufferedInputStream in = new BufferedInputStream(body, 1 << 16);
		in.mark(2);
		int first = in.read();
		int second = in.read();
		in.reset();
		return first == 0x1f && second == 0x8b ? new GZIPInputStream(in, 1 << 16) : in;
	}
}
